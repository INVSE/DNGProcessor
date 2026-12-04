package amirz.dngprocessor.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * Split preview: the v5 reference on the left, the edited render on the right.
 * Dragging the divider changes the split; holding the compare button shows the
 * reference full-frame without moving the divider. Pinch zooms the preview and
 * a 1:1 toggle maps one preview pixel to one screen pixel; when zoomed, a
 * one-finger drag pans instead of moving the divider.
 */
public class CompareView extends View {
    public interface ZoomListener {
        void onZoomChanged(boolean oneToOne);
    }

    private static final float MAX_ZOOM = 8f;

    private final Paint mPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint mLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mDst = new RectF();
    private final ScaleGestureDetector mScaleDetector;

    private Bitmap mEdited;
    private Bitmap mBaseline;
    private float mSplit = 0.5f;
    private boolean mCompare = true;
    private boolean mPeekBaseline;
    private float mZoom = 1f;
    private float mPanX;
    private float mPanY;
    private float mLastX;
    private float mLastY;
    private boolean mPanning;
    private boolean mOneToOne;
    private ZoomListener mZoomListener;

    public CompareView(Context context) {
        this(context, null);
    }

    public CompareView(Context context, AttributeSet attrs) {
        super(context, attrs);
        mLine.setColor(0xFFFF6A00);
        mLine.setStrokeWidth(dp(1.5f));
        mLine.setStyle(Paint.Style.STROKE);
        setBackgroundColor(Color.BLACK);
        mScaleDetector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        if (mEdited == null) {
                            return false;
                        }
                        float next = clamp(mZoom * detector.getScaleFactor(), 1f, MAX_ZOOM);
                        if (next != mZoom) {
                            boolean wasOneToOne = mOneToOne;
                            mZoom = next;
                            mOneToOne = false;
                            if (mZoom <= 1f) {
                                mPanX = 0f;
                                mPanY = 0f;
                            }
                            if (wasOneToOne) {
                                notifyZoom();
                            }
                            invalidate();
                        }
                        return true;
                    }
                });
    }

    public void setBitmaps(Bitmap edited, Bitmap baseline) {
        mEdited = edited;
        mBaseline = baseline;
        invalidate();
    }

    public void resetView() {
        mZoom = 1f;
        mPanX = 0f;
        mPanY = 0f;
        mOneToOne = false;
        notifyZoom();
        invalidate();
    }

    public void setZoomListener(ZoomListener listener) {
        mZoomListener = listener;
    }

    public void setOneToOne(boolean enabled) {
        mOneToOne = enabled;
        mPanX = 0f;
        mPanY = 0f;
        mZoom = enabled ? oneToOneZoom() : 1f;
        notifyZoom();
        invalidate();
    }

    public boolean isOneToOne() {
        return mOneToOne;
    }

    public void setCompareEnabled(boolean enabled) {
        mCompare = enabled;
        invalidate();
    }

    public boolean isCompareEnabled() {
        return mCompare;
    }

    public void setPeekBaseline(boolean peek) {
        mPeekBaseline = peek;
        invalidate();
    }

    public boolean hasImage() {
        return mEdited != null;
    }

    public boolean hasBaseline() {
        return mBaseline != null;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (mEdited == null) {
            return;
        }

        computeDst(mEdited);

        if (mPeekBaseline || !mCompare || mBaseline == null) {
            canvas.drawBitmap(mPeekBaseline && mBaseline != null ? mBaseline : mEdited,
                    null, mDst, mPaint);
            return;
        }

        canvas.drawBitmap(mBaseline, null, mDst, mPaint);

        float x = mDst.left + mDst.width() * mSplit;
        canvas.save();
        canvas.clipRect(x, mDst.top, mDst.right, mDst.bottom);
        canvas.drawBitmap(mEdited, null, mDst, mPaint);
        canvas.restore();

        canvas.drawLine(x, mDst.top, x, mDst.bottom, mLine);

        float cx = x;
        float cy = mDst.centerY();
        mLine.setStyle(Paint.Style.FILL);
        canvas.drawCircle(cx, cy, dp(4f), mLine);
        mLine.setStyle(Paint.Style.STROKE);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (mEdited == null) {
            return false;
        }

        mScaleDetector.onTouchEvent(event);
        if (mScaleDetector.isInProgress()) {
            mPanning = false;
            return true;
        }

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mLastX = event.getX();
                mLastY = event.getY();
                mPanning = canPan();
                if (mPanning) {
                    return true;
                }
                return updateSplit(event);
            case MotionEvent.ACTION_POINTER_DOWN:
                mPanning = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (mPanning) {
                    mPanX += event.getX() - mLastX;
                    mPanY += event.getY() - mLastY;
                    mLastX = event.getX();
                    mLastY = event.getY();
                    invalidate();
                    return true;
                }
                return updateSplit(event);
            case MotionEvent.ACTION_POINTER_UP:
                mPanning = canPan();
                mLastX = event.getX(0);
                mLastY = event.getY(0);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                mPanning = false;
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private boolean updateSplit(MotionEvent event) {
        if (!mCompare || mBaseline == null || mDst.width() <= 0) {
            return false;
        }
        mSplit = clamp((event.getX() - mDst.left) / mDst.width());
        invalidate();
        return true;
    }

    private boolean canPan() {
        return mZoom > 1.001f;
    }

    private void computeDst(Bitmap bitmap) {
        float viewW = getWidth();
        float viewH = getHeight();
        float pad = dp(2f);
        float availableW = Math.max(1f, viewW - pad * 2);
        float availableH = Math.max(1f, viewH - pad * 2);
        float fit = Math.min(availableW / bitmap.getWidth(),
                availableH / bitmap.getHeight());

        if (mOneToOne) {
            mZoom = oneToOneZoom(fit);
        }

        float scale = fit * mZoom;
        float w = bitmap.getWidth() * scale;
        float h = bitmap.getHeight() * scale;
        float maxX = Math.max(0f, (w - availableW) / 2f);
        float maxY = Math.max(0f, (h - availableH) / 2f);
        mPanX = clamp(mPanX, -maxX, maxX);
        mPanY = clamp(mPanY, -maxY, maxY);

        float left = (viewW - w) / 2f + mPanX;
        float top = (viewH - h) / 2f + mPanY;
        if (mOneToOne) {
            left = Math.round(left);
            top = Math.round(top);
        }
        mDst.set(left, top, left + w, top + h);
    }

    private float oneToOneZoom() {
        return oneToOneZoom(fitScale());
    }

    private float oneToOneZoom(float fit) {
        return fit > 0f ? Math.max(1f, 1f / fit) : 1f;
    }

    private float fitScale() {
        if (mEdited == null || getWidth() == 0 || getHeight() == 0) {
            return 1f;
        }
        float pad = dp(2f);
        float availableW = Math.max(1f, getWidth() - pad * 2);
        float availableH = Math.max(1f, getHeight() - pad * 2);
        return Math.min(availableW / mEdited.getWidth(),
                availableH / mEdited.getHeight());
    }

    private void notifyZoom() {
        if (mZoomListener != null) {
            mZoomListener.onZoomChanged(mOneToOne);
        }
    }

    private float clamp(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    private float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }
}
