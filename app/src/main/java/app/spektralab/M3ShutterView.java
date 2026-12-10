package app.spektralab;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * The main circular camera shutter button, Google-Camera-like and flat
 * Material 3: a 72dp circle, a 4dp onSurface outer ring and a 56dp
 * inverseSurface inner disc (dark disc on a light theme, light disc on a
 * dark theme). While pressed the inner disc scales to 0.88 and a 3dp
 * primary ring appears just inside the outer ring; release restores with
 * a 120ms animator. Haptic on press down only; the activity plays the
 * shutter sound on fire.
 *
 * <p>Fires {@link OnShutterListener#onShutter} on ACTION_UP when the press
 * started inside the circle and the finger is still inside (12dp
 * tolerance); never on ACTION_DOWN. No shadow layer, no gradients.
 * All colours come from {@link M3Theme}.
 */
public class M3ShutterView extends View {

    public interface OnShutterListener {
        void onShutter();
    }

    private static final float SIZE_DP = 72f;
    private static final float OUTER_STROKE_DP = 4f;
    private static final float DISC_DP = 56f;
    private static final float PRIMARY_RING_DP = 3f;
    private static final float PRESSED_SCALE = 0.88f;
    private static final float TOLERANCE_DP = 12f;
    private static final long ANIM_MS = 120L;

    private M3Theme theme;
    private OnShutterListener listener;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private boolean pressed;
    private float discScale = 1f;
    private ValueAnimator scaleAnimator;

    public M3ShutterView(Context context) {
        super(context);
        theme = M3Theme.load(context);
        setClickable(true);
        paint.setStyle(Paint.Style.FILL);
    }

    public void setTheme(M3Theme t) {
        if (t == null) return;
        theme = t;
        invalidate();
    }

    public void setOnShutterListener(OnShutterListener l) {
        listener = l;
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.38f);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        // Honour the spec: the deck gives this view weight 1, so it must
        // actually fill the middle column. The old code always measured
        // 72dp, which collapsed the whole deck to the left of the screen
        // (build #37 screenshot: shutter off-centre, dead space right).
        // The circle is drawn centred in the measured bounds, so a wider
        // measure still puts it dead centre.
        final int size = (int) dp(SIZE_DP);
        setMeasuredDimension(resolveSize(size, widthMeasureSpec),
                resolveSize(size, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final M3Theme t = theme;
        final float cx = getWidth() / 2f;
        final float cy = getHeight() / 2f;
        final float outerR = dp(SIZE_DP) / 2f - dp(OUTER_STROKE_DP) / 2f;

        // Outer ring: 4dp onSurface stroke.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(OUTER_STROKE_DP));
        paint.setColor(t.onSurface);
        canvas.drawCircle(cx, cy, outerR, paint);

        // Primary ring while pressed, just inside the outer ring.
        if (pressed) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(PRIMARY_RING_DP));
            paint.setColor(t.primary);
            canvas.drawCircle(cx, cy,
                    outerR - dp(OUTER_STROKE_DP) / 2f
                            - dp(PRIMARY_RING_DP) / 2f, paint);
        }

        // Inner disc: the theme's shutter colour -- the inverse surface
        // by default, a signature colour on the classic presets
        // (Leica red, Fuji green, Kodak yellow). Scaled while pressed.
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(t.shutter);
        canvas.drawCircle(cx, cy, dp(DISC_DP) / 2f * discScale, paint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        final float cx = getWidth() / 2f;
        final float cy = getHeight() / 2f;
        final float dx = event.getX() - cx;
        final float dy = event.getY() - cy;
        final float dist = (float) Math.hypot(dx, dy);
        final float insideR = dp(SIZE_DP) / 2f;
        final float toleranceR = insideR + dp(TOLERANCE_DP);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (dist > insideR) return false;
                pressed = true;
                animateDiscScale(PRESSED_SCALE);
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (pressed && dist > toleranceR) {
                    pressed = false;
                    animateDiscScale(1f);
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                final boolean fire = pressed && dist <= toleranceR;
                pressed = false;
                animateDiscScale(1f);
                invalidate();
                if (fire) {
                    performClick();
                    if (listener != null) listener.onShutter();
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                pressed = false;
                animateDiscScale(1f);
                invalidate();
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private void animateDiscScale(float target) {
        if (scaleAnimator != null) scaleAnimator.cancel();
        scaleAnimator = ValueAnimator.ofFloat(discScale, target);
        scaleAnimator.setDuration(ANIM_MS);
        scaleAnimator.addUpdateListener(
                a -> {
                    discScale = (float) a.getAnimatedValue();
                    invalidate();
                });
        scaleAnimator.start();
    }

    private float dp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }
}
