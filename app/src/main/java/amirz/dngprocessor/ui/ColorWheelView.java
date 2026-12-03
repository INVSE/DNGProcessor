package amirz.dngprocessor.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

/**
 * Hue/saturation wheel for one tonal range. The centre is neutral; dragging
 * towards the rim increases saturation and the angle selects the hue.
 */
public class ColorWheelView extends View {
    public interface Listener {
        void onColorChanged(float hue, float saturation, boolean committed);
    }

    private static final int[] HUE_COLORS = {
            0xFFFF3B30, 0xFFFFCC00, 0xFF34C759, 0xFF32ADE6,
            0xFF007AFF, 0xFFAF52DE, 0xFFFF2D55, 0xFFFF3B30
    };

    private final Paint mSweepPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mWhitePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mCrossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float mHue;
    private float mSaturation;
    private float mCx;
    private float mCy;
    private float mRadius;
    private Listener mListener;

    public ColorWheelView(Context context) {
        this(context, null);
    }

    public ColorWheelView(Context context, AttributeSet attrs) {
        super(context, attrs);
        mRingPaint.setStyle(Paint.Style.STROKE);
        mRingPaint.setStrokeWidth(dp(1f));
        mRingPaint.setColor(0xFF2A2D31);
        mCrossPaint.setColor(0x33FFFFFF);
        mCrossPaint.setStrokeWidth(dp(0.5f));
        mDotPaint.setStyle(Paint.Style.STROKE);
        mDotPaint.setStrokeWidth(dp(1.5f));
    }

    public void setListener(Listener listener) {
        mListener = listener;
    }

    public void setColor(float hue, float saturation) {
        mHue = ((hue % 360f) + 360f) % 360f;
        mSaturation = Math.max(0f, Math.min(1f, saturation));
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        mCx = w / 2f;
        mCy = h / 2f;
        mRadius = Math.min(w, h) / 2f - dp(5f);
        if (mRadius < dp(8f)) {
            mRadius = Math.max(1f, Math.min(w, h) / 2f);
        }

        mSweepPaint.setShader(new SweepGradient(mCx, mCy, HUE_COLORS, null));
        mWhitePaint.setShader(new RadialGradient(mCx, mCy, mRadius,
                new int[] {0xFFFFFFFF, 0xFFFFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.18f, 1f}, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (mRadius <= 0f) {
            return;
        }

        canvas.drawCircle(mCx, mCy, mRadius, mSweepPaint);
        canvas.drawCircle(mCx, mCy, mRadius, mWhitePaint);
        canvas.drawCircle(mCx, mCy, mRadius, mRingPaint);

        canvas.drawLine(mCx - mRadius, mCy, mCx + mRadius, mCy, mCrossPaint);
        canvas.drawLine(mCx, mCy - mRadius, mCx, mCy + mRadius, mCrossPaint);

        double angle = Math.toRadians(mHue);
        float x = mCx + (float) Math.cos(angle) * mRadius * mSaturation;
        float y = mCy + (float) Math.sin(angle) * mRadius * mSaturation;

        mDotPaint.setColor(Color.BLACK);
        mDotPaint.setStrokeWidth(dp(3.5f));
        canvas.drawCircle(x, y, dp(5f), mDotPaint);
        mDotPaint.setColor(Color.WHITE);
        mDotPaint.setStrokeWidth(dp(1.5f));
        canvas.drawCircle(x, y, dp(5f), mDotPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) {
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE:
                updateFromTouch(event.getX(), event.getY());
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                updateFromTouch(event.getX(), event.getY());
                if (mListener != null) {
                    mListener.onColorChanged(mHue, mSaturation, true);
                }
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private void updateFromTouch(float x, float y) {
        float dx = x - mCx;
        float dy = y - mCy;
        float distance = (float) Math.hypot(dx, dy);
        if (distance > 1f) {
            mHue = (float) Math.toDegrees(Math.atan2(dy, dx));
            if (mHue < 0f) {
                mHue += 360f;
            }
        }
        mSaturation = Math.min(1f, distance / mRadius);
        invalidate();
        if (mListener != null) {
            mListener.onColorChanged(mHue, mSaturation, false);
        }
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }
}
