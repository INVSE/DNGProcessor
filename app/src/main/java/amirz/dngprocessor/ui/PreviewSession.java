package amirz.dngprocessor.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;

import amirz.dngprocessor.Preferences;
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
            baseline = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);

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
            converter.renderOutput(document.buildProcess(Preferences.v5Baseline()), baseline);

            if (generation != mGeneration) {
                converter.close();
                return;
            }

            mDocument = document;
            mConverter = converter;
            mEdited = edited;
            mBaseline = baseline;
            Log.d(TAG, "first preview in "
                    + (System.nanoTime() - startedAt) / 1_000_000 + " ms");
            postPreview(generation, document, edited, baseline);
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
            Log.d(TAG, "look render in "
                    + (System.nanoTime() - startedAt) / 1_000_000 + " ms");
            postPreview(generation, mDocument, mEdited, mBaseline);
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
        mDocument = null;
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
