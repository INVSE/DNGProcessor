package amirz.dngprocessor.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

/**
 * Split preview: the v5 reference on the left, the edited render on the right.
 * Dragging the divider changes the split; holding the compare button shows the
 * reference full-frame without moving the divider.
 */
public class CompareView extends View {
    private final Paint mPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint mLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mDst = new RectF();

    private Bitmap mEdited;
    private Bitmap mBaseline;
    private float mSplit = 0.5f;
    private boolean mCompare = true;
    private boolean mPeekBaseline;

    public CompareView(Context context) {
        this(context, null);
    }

    public CompareView(Context context, AttributeSet attrs) {
        super(context, attrs);
        mLine.setColor(0xFFFF6A00);
        mLine.setStrokeWidth(dp(1.5f));
        mLine.setStyle(Paint.Style.STROKE);
        setBackgroundColor(Color.BLACK);
    }

    public void setBitmaps(Bitmap edited, Bitmap baseline) {
        mEdited = edited;
        mBaseline = baseline;
        invalidate();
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
        if (!mCompare || mEdited == null || mBaseline == null) {
            return false;
        }

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE:
                if (mDst.width() > 0) {
                    mSplit = clamp((event.getX() - mDst.left) / mDst.width());
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private void computeDst(Bitmap bitmap) {
        float viewW = getWidth();
        float viewH = getHeight();
        float pad = dp(2f);
        float availableW = Math.max(1f, viewW - pad * 2);
        float availableH = Math.max(1f, viewH - pad * 2);

        float scale = Math.min(availableW / bitmap.getWidth(),
                availableH / bitmap.getHeight());
        float w = bitmap.getWidth() * scale;
        float h = bitmap.getHeight() * scale;
        float left = (viewW - w) / 2f;
        float top = (viewH - h) / 2f;
        mDst.set(left, top, left + w, top + h);
    }

    private float clamp(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }
}
