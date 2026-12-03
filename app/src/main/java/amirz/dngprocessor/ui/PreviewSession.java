package amirz.dngprocessor.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;

import amirz.dngprocessor.params.EditSettings;
import amirz.dngprocessor.parser.DngDocument;
import amirz.dngprocessor.parser.DngParser;

/**
 * Owns the GL context and the parsed DNG for the darkroom preview.
 *
 * <p>Demosaic, analysis and blur run once per opened file. Every later look
 * change only re-runs the v5 output stage into the small preview bitmap, which
 * keeps slider feedback interactive. Export still runs the full-resolution
 * pipeline in {@link amirz.dngprocessor.parser.DngParser#run()}.</p>
 */
public final class PreviewSession {
    private static final String TAG = "PreviewSession";
    public interface Listener {
        void onPreview(DngDocument document, Bitmap edited, Bitmap baseline);

        void onPreviewError(String message);
    }

    private final Context mContext;
    private final HandlerThread mThread;
    private final Handler mWorker;
    private final Handler mMain = new Handler(Looper.getMainLooper());

    private DngDocument mDocument;
    private amirz.dngprocessor.legacy.RawConverter mConverter;
    private Bitmap mEdited;
    private Bitmap mBaseline;
    private Bitmap mEditedDisplay;
    private Bitmap mBaselineDisplay;
    private int mOrientation = 1;
    private Listener mListener;

    private volatile int mGeneration;
    private boolean mClosed;

    public PreviewSession(Context context) {
        mContext = context.getApplicationContext();
        mThread = new HandlerThread("dng-darkroom");
        mThread.start();
        mWorker = new Handler(mThread.getLooper());
    }

    public void open(Uri uri, String name, DngParser.Options options,
                     EditSettings settings, Listener listener) {
        if (mClosed) {
            return;
        }
        final int generation = ++mGeneration;
        mListener = listener;
        EditSettings snapshot = settings.copy();
        mWorker.post(() -> openOnWorker(generation, uri, name, options, snapshot));
    }

    public void update(EditSettings settings) {
        if (mClosed) {
            return;
        }
        final int generation = mGeneration;
        EditSettings snapshot = settings.copy();
        mWorker.post(() -> updateOnWorker(generation, snapshot));
    }

    public void close() {
        if (mClosed) {
            return;
        }
        mClosed = true;
        mGeneration++;
        mListener = null;
        mWorker.post(() -> {
            releaseDocument();
            mThread.quitSafely();
        });
    }

    private void openOnWorker(int generation, Uri uri, String name,
                              DngParser.Options options, EditSettings settings) {
        releaseDocument();
        amirz.dngprocessor.legacy.RawConverter converter = null;
        Bitmap edited = null;
        Bitmap baseline = null;
        long startedAt = System.nanoTime();
        try {
            DngDocument document = DngParser.parse(mContext, uri, name, options);
            if (generation != mGeneration) {
                if (converter != null) {
                    converter.close();
                }
                return;
            }

            int maxEdge = Math.max(1440,
                    mContext.getResources().getDisplayMetrics().widthPixels);
            maxEdge = Math.min(2048, maxEdge);
            float scale = Math.min(1f,
                    maxEdge / (float) Math.max(document.cropWidth, document.cropHeight));
            int width = Math.max(1, Math.round(document.cropWidth * scale));
            int height = Math.max(1, Math.round(document.cropHeight * scale));
            Log.d(TAG, "preview " + width + "x" + height
                    + " crop " + document.cropWidth + "x" + document.cropHeight);

            edited = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            baseline = decodePreview(document.previewJpeg, width, height);

            // Shader sources are static in the legacy renderer; load them now
            // that a document exists, before the first RawConverter is built.
            amirz.dngprocessor.legacy.Shaders.load(mContext);

            converter = new amirz.dngprocessor.legacy.RawConverter(
                    document.sensor, document.buildProcess(settings),
                    document.raw, edited);
            converter.setRenderSize(document.cropWidth, document.cropHeight);
            converter.sensorToIntermediate();
            converter.analyzeIntermediate();
            converter.blurIntermediate();
            converter.renderOutput(document.buildProcess(settings), edited);

            if (generation != mGeneration) {
                converter.close();
                return;
            }

            mDocument = document;
            mConverter = converter;
            mEdited = edited;
            mBaseline = baseline;
            mOrientation = document.orientation;
            mEditedDisplay = orientationBitmap(edited, mOrientation, null);
            mBaselineDisplay = baseline == null
                    ? null : orientationBitmap(baseline, mOrientation, null);
            Log.d(TAG, "first preview in "
                    + (System.nanoTime() - startedAt) / 1_000_000 + " ms");
            postPreview(generation, document, mEditedDisplay, mBaselineDisplay);
        } catch (Throwable t) {
            Log.e(TAG, "Preview failed", t);
            if (converter != null) {
                converter.close();
            }
            postError(generation, t);
        }
    }

    private void updateOnWorker(int generation, EditSettings settings) {
        if (generation != mGeneration || mDocument == null || mConverter == null) {
            return;
        }
        try {
            long startedAt = System.nanoTime();
            mConverter.renderOutput(mDocument.buildProcess(settings), mEdited);
            if (mEditedDisplay != mEdited) {
                drawOriented(mEdited, mEditedDisplay, mOrientation);
            }
            Log.d(TAG, "look render in "
                    + (System.nanoTime() - startedAt) / 1_000_000 + " ms");
            postPreview(generation, mDocument, mEditedDisplay, mBaselineDisplay);
        } catch (Throwable t) {
            Log.e(TAG, "Preview update failed", t);
            postError(generation, t);
        }
    }

    private void releaseDocument() {
        if (mConverter != null) {
            mConverter.close();
            mConverter = null;
        }
        // The bitmaps may still be referenced by the visible view; let the GC
        // collect them instead of recycling pixels out from under a draw call.
        mEdited = null;
        mBaseline = null;
        mEditedDisplay = null;
        mBaselineDisplay = null;
        mDocument = null;
    }

    /**
     * Returns a display-oriented bitmap. For orientation 1 the source is
     * returned as-is; other orientations use a preallocated target.
     */
    private static Bitmap orientationBitmap(Bitmap source, int orientation, Bitmap reuse) {
        if (orientation == 1 || orientation == 0) {
            return source;
        }
        Matrix matrix = orientationMatrix(orientation, source.getWidth(), source.getHeight());
        RectF bounds = new RectF(0, 0, source.getWidth(), source.getHeight());
        matrix.mapRect(bounds);
        int width = Math.round(bounds.width());
        int height = Math.round(bounds.height());
        Bitmap target = reuse != null && reuse.getWidth() == width && reuse.getHeight() == height
                ? reuse : Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        drawOriented(source, target, orientation);
        return target;
    }

    private static void drawOriented(Bitmap source, Bitmap target, int orientation) {
        Matrix matrix = orientationMatrix(orientation, source.getWidth(), source.getHeight());
        RectF bounds = new RectF(0, 0, source.getWidth(), source.getHeight());
        matrix.mapRect(bounds);
        matrix.postTranslate(-bounds.left, -bounds.top);

        Canvas canvas = new Canvas(target);
        canvas.drawColor(Color.BLACK);
        canvas.drawBitmap(source, matrix,
                new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG));
    }

    private static Matrix orientationMatrix(int orientation, int width, int height) {
        Matrix matrix = new Matrix();
        switch (orientation) {
            case 2:
                matrix.setScale(-1f, 1f);
                break;
            case 3:
                matrix.setRotate(180f);
                break;
            case 4:
                matrix.setScale(1f, -1f);
                break;
            case 5:
                matrix.setRotate(90f);
                matrix.postScale(-1f, 1f);
                break;
            case 6:
                matrix.setRotate(90f);
                break;
            case 7:
                matrix.setRotate(-90f);
                matrix.postScale(-1f, 1f);
                break;
            case 8:
                matrix.setRotate(-90f);
                break;
            default:
                matrix.setScale(1f, 1f);
                break;
        }
        return matrix;
    }

    /**
     * Scales the embedded JPEG preview to the raw crop aspect. This is the
     * image the phone's gallery shows for a DNG and the comparison reference.
     */
    private static Bitmap decodePreview(byte[] jpeg, int width, int height) {
        if (jpeg == null || jpeg.length == 0) {
            return null;
        }
        Bitmap source = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        if (source == null) {
            return null;
        }

        Bitmap output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(output);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);

        float targetAspect = width / (float) height;
        float sourceAspect = source.getWidth() / (float) source.getHeight();
        Rect src;
        if (sourceAspect > targetAspect) {
            int cropWidth = Math.round(source.getHeight() * targetAspect);
            int left = (source.getWidth() - cropWidth) / 2;
            src = new Rect(left, 0, left + cropWidth, source.getHeight());
        } else {
            int cropHeight = Math.round(source.getWidth() / targetAspect);
            int top = (source.getHeight() - cropHeight) / 2;
            src = new Rect(0, top, source.getWidth(), top + cropHeight);
        }
        canvas.drawBitmap(source, src, new Rect(0, 0, width, height), paint);
        source.recycle();
        return output;
    }

    private void postPreview(int generation, DngDocument document,
                             Bitmap edited, Bitmap baseline) {
        mMain.post(() -> {
            if (generation != mGeneration || mClosed) {
                return;
            }
            Listener listener = mListener;
            if (listener != null) {
                listener.onPreview(document, edited, baseline);
            }
        });
    }

    private void postError(int generation, Throwable t) {
        final String message = t.getMessage() != null
                ? t.getMessage() : t.getClass().getSimpleName();
        mMain.post(() -> {
            if (generation != mGeneration || mClosed) {
                return;
            }
            Listener listener = mListener;
            if (listener != null) {
                listener.onPreviewError(message);
            }
        });
    }
}
