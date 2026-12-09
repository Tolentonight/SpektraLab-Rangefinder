package app.spektralab;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * Material 3 slider (EV exposure compensation).
 *
 * <p>Flat Material 3: 4dp track with rounded ends (inactive
 * surfaceContainerHighest, active part primary), 20dp primary thumb, and
 * a 2dp onSurface ring only while pressed/dragging. No ticks, no shadows,
 * no gradients. Snap points come from {@link #setSteps}; the reported
 * value is always one of them, while the thumb interpolates smoothly.
 *
 * <p>Colours come only from {@link M3Theme} (dynamic wallpaper palette on
 * Android 12+, baseline Material 3 light/dark otherwise).
 */
public class M3SliderView extends View {

    public interface OnValueChangeListener {
        void onValueChanged(float value);
    }

    private static final long SNAP_MS = 120L;
    private static final float DISABLED_ALPHA = 0.38f;

    private final float density;
    private M3Theme theme;
    private float[] steps = new float[]{0f};
    private float value;
    private float lastReported;
    private float thumbFraction;
    private boolean dragging;
    private boolean pressed;
    private OnValueChangeListener listener;
    private ValueAnimator snapAnimator;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();

    public M3SliderView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        theme = M3Theme.load(context);
        ringPaint.setStyle(Paint.Style.STROKE);
        setClickable(true);
    }

    /** Replace the theme (loaded from the context by default). */
    public void setTheme(M3Theme t) {
        if (t != null) {
            theme = t;
            invalidate();
        }
    }

    /** The snap points, e.g. the EV steps. The array is copied. */
    public void setSteps(float[] steps) {
        if (steps == null || steps.length == 0) {
            this.steps = new float[]{0f};
        } else {
            this.steps = steps.clone();
        }
        value = nearestStepValue(value);
        lastReported = value;
        thumbFraction = fractionForValue(value);
        invalidate();
    }

    /** Set to the nearest step. No listener callback, no animation. */
    public void setValue(float v) {
        cancelSnap();
        value = nearestStepValue(v);
        lastReported = value;
        thumbFraction = fractionForValue(value);
        invalidate();
    }

    public float getValue() {
        return value;
    }

    public void setOnValueChangeListener(OnValueChangeListener l) {
        listener = l;
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        if (!enabled) {
            dragging = false;
            pressed = false;
            cancelSnap();
        }
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        final int w = MeasureSpec.getSize(widthMeasureSpec);
        final int hMode = MeasureSpec.getMode(heightMeasureSpec);
        final int h = hMode == MeasureSpec.EXACTLY
                ? MeasureSpec.getSize(heightMeasureSpec)
                : (int) dp(48f);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        final float w = getWidth();
        final float h = getHeight();
        final float thumbR = dp(10f);
        final float trackH = dp(4f);
        final float cy = h / 2f;
        final float left = thumbR;
        final float right = w - thumbR;
        final float thumbX = left + thumbFraction * (right - left);
        final float a = isEnabled() ? 1f : DISABLED_ALPHA;

        trackPaint.setColor(M3Theme.alpha(theme.surfaceContainerHighest, a));
        trackRect.set(left, cy - trackH / 2f, right, cy + trackH / 2f);
        canvas.drawRoundRect(trackRect, trackH / 2f, trackH / 2f, trackPaint);

        if (thumbX > left + 1f) {
            activePaint.setColor(M3Theme.alpha(theme.primary, a));
            trackRect.set(left, cy - trackH / 2f, thumbX, cy + trackH / 2f);
            canvas.drawRoundRect(trackRect, trackH / 2f, trackH / 2f,
                    activePaint);
        }

        thumbPaint.setColor(M3Theme.alpha(theme.primary, a));
        canvas.drawCircle(thumbX, cy, thumbR, thumbPaint);
        if (pressed || dragging) {
            ringPaint.setColor(M3Theme.alpha(theme.onSurface, a));
            ringPaint.setStrokeWidth(dp(2f));
            canvas.drawCircle(thumbX, cy, thumbR + dp(1f), ringPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        final float x = e.getX();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                cancelSnap();
                dragging = true;
                pressed = true;
                final float thumbX = thumbCenterX();
                if (Math.abs(x - thumbX) <= dp(24f)) {
                    // Grabbed the thumb: jump straight to the touch.
                    thumbFraction = fractionForX(x);
                    reportStepChange(true);
                } else {
                    // Tapped elsewhere: glide the thumb toward the touch;
                    // the value settles (and reports) when the glide ends.
                    animateThumbTo(fractionForX(x));
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!dragging) return true;
                cancelSnap();
                thumbFraction = fractionForX(x);
                reportStepChange(true);
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (!dragging) return true;
                dragging = false;
                pressed = false;
                // Settle on the nearest step; the landing reports once.
                value = nearestStepValue(fractionToValue(thumbFraction));
                animateThumbTo(fractionForValue(value));
                invalidate();
                return true;
            default:
                return true;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        cancelSnap();
    }

    /** Snap the thumb to a fraction over 120ms. When it lands, the value
     *  becomes the nearest step and is reported if it changed. A cancelled
     *  glide (finger took over, or release cut it short) never reports. */
    private void animateThumbTo(float target) {
        cancelSnap();
        final float from = thumbFraction;
        if (from == target) {
            finishMove(target);
            return;
        }
        snapAnimator = ValueAnimator.ofFloat(from, target);
        snapAnimator.setDuration(SNAP_MS);
        snapAnimator.setInterpolator(new DecelerateInterpolator());
        snapAnimator.addUpdateListener(
                anim -> {
                    thumbFraction = (Float) anim.getAnimatedValue();
                    invalidate();
                });
        snapAnimator.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (cancelled) return;
                thumbFraction = target;
                finishMove(target);
                invalidate();
            }
        });
        snapAnimator.start();
    }

    /** The value for a landed thumb position; report it if it changed. */
    private void finishMove(float fraction) {
        value = nearestStepValue(fractionToValue(fraction));
        if (value != lastReported) {
            lastReported = value;
            if (listener != null) listener.onValueChanged(value);
        }
    }

    /** While dragging: the value follows the finger; a step change ticks
     *  once and reports. Returns true when the step changed. */
    private boolean reportStepChange(boolean haptic) {
        final float stepped = nearestStepValue(fractionToValue(thumbFraction));
        if (stepped == value) return false;
        value = stepped;
        lastReported = value;
        if (haptic) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        if (listener != null) listener.onValueChanged(value);
        return true;
    }

    private void cancelSnap() {
        if (snapAnimator != null) {
            snapAnimator.cancel();
            snapAnimator = null;
        }
    }

    private float thumbCenterX() {
        final float thumbR = dp(10f);
        return thumbR + thumbFraction * (getWidth() - 2f * thumbR);
    }

    private float fractionForX(float x) {
        final float thumbR = dp(10f);
        final float span = getWidth() - 2f * thumbR;
        if (span <= 0f) return 0f;
        return clamp((x - thumbR) / span);
    }

    private float fractionToValue(float fraction) {
        return minStep() + clamp(fraction) * (maxStep() - minStep());
    }

    private float fractionForValue(float v) {
        final float span = maxStep() - minStep();
        if (span <= 0f) return 0f;
        return clamp((v - minStep()) / span);
    }

    private float nearestStepValue(float v) {
        float best = steps[0];
        float bestDist = Math.abs(v - best);
        for (int i = 1; i < steps.length; i++) {
            final float d = Math.abs(v - steps[i]);
            if (d < bestDist) {
                bestDist = d;
                best = steps[i];
            }
        }
        return best;
    }

    private float minStep() {
        return steps[0];
    }

    private float maxStep() {
        return steps[steps.length - 1];
    }

    private static float clamp(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private float dp(float v) {
        return Math.round(v * density);
    }
}
