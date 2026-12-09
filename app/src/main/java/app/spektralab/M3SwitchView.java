package app.spektralab;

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
 * Material 3 switch.
 *
 * <p>Flat Material 3, fixed 52x32dp: a capsule track, OFF is a
 * surfaceContainerHighest fill with a 2dp outline stroke and an outline
 * thumb on the left; ON is a primary fill with an onPrimary thumb on the
 * right. The thumb is 24dp and grows to 28dp while pressed. Thumb
 * position and colours animate over 150ms. No shadows, no gradients.
 *
 * <p>The checked-change listener fires only from user interaction
 * ({@link #performClick}); {@link #setChecked} never fires it.
 * Colours come only from {@link M3Theme}.
 */
public class M3SwitchView extends View {

    public interface OnCheckedChangeListener {
        void onCheckedChanged(boolean checked);
    }

    private static final long ANIM_MS = 150L;
    private static final float DISABLED_ALPHA = 0.38f;

    private final float density;
    private M3Theme theme;
    private boolean checked;
    /** 0 = fully off, 1 = fully on; drives thumb position and colours. */
    private float progress;
    private boolean pressed;
    private OnCheckedChangeListener listener;
    private ValueAnimator animator;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();

    public M3SwitchView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        theme = M3Theme.load(context);
        strokePaint.setStyle(Paint.Style.STROKE);
        setClickable(true);
    }

    /** Replace the theme (loaded from the context by default). */
    public void setTheme(M3Theme t) {
        if (t != null) {
            theme = t;
            invalidate();
        }
    }

    /** Set instantly: no listener, no animation. */
    public void setChecked(boolean checked) {
        setChecked(checked, false);
    }

    /** Set with or without the 150ms thumb/colour animation. The
     *  listener is never fired from here. */
    public void setChecked(boolean checked, boolean animate) {
        cancelAnim();
        this.checked = checked;
        final float target = checked ? 1f : 0f;
        if (!animate || progress == target) {
            progress = target;
            invalidate();
            return;
        }
        final float from = progress;
        animator = ValueAnimator.ofFloat(from, target);
        animator.setDuration(ANIM_MS);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(
                anim -> {
                    progress = (Float) anim.getAnimatedValue();
                    invalidate();
                });
        animator.start();
    }

    public boolean isChecked() {
        return checked;
    }

    public void setOnCheckedChangeListener(OnCheckedChangeListener l) {
        listener = l;
    }

    /** User tap (or an accessibility activation): toggle, animate, fire
     *  the listener once, and give a light haptic. */
    @Override
    public boolean performClick() {
        super.performClick();
        setChecked(!checked, true);
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (listener != null) listener.onCheckedChanged(checked);
        return true;
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        if (!enabled) {
            pressed = false;
            cancelAnim();
        }
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension((int) dp(52f), (int) dp(32f));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        final float a = isEnabled() ? 1f : DISABLED_ALPHA;
        final float w = dp(52f);
        final float h = dp(32f);

        // Track: surfaceContainerHighest -> primary as it turns on.
        trackPaint.setColor(M3Theme.alpha(
                lerpColor(theme.surfaceContainerHighest, theme.primary,
                        progress), a));
        trackRect.set(0f, 0f, w, h);
        canvas.drawRoundRect(trackRect, h / 2f, h / 2f, trackPaint);

        // OFF stroke: 2dp outline, fading out as the switch turns on.
        if (progress < 1f) {
            strokePaint.setColor(M3Theme.alpha(theme.outline,
                    a * (1f - progress)));
            strokePaint.setStrokeWidth(dp(2f));
            trackRect.set(dp(1f), dp(1f), w - dp(1f), h - dp(1f));
            canvas.drawRoundRect(trackRect, h / 2f - dp(1f),
                    h / 2f - dp(1f), strokePaint);
        }

        // Thumb: 24dp (28dp while pressed), outline -> onPrimary, sliding
        // from the 4dp left inset to the 4dp right inset.
        final float cx = dp(16f) + progress * (dp(36f) - dp(16f));
        final float r = pressed ? dp(14f) : dp(12f);
        thumbPaint.setColor(M3Theme.alpha(
                lerpColor(theme.outline, theme.onPrimary, progress), a));
        canvas.drawCircle(cx, h / 2f, r, thumbPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = true;
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                final boolean inside = e.getX() >= 0f && e.getX() <= getWidth()
                        && e.getY() >= 0f && e.getY() <= getHeight();
                if (pressed != inside) {
                    pressed = inside;
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                pressed = false;
                invalidate();
                if (e.getX() >= 0f && e.getX() <= getWidth()
                        && e.getY() >= 0f && e.getY() <= getHeight()) {
                    performClick();
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                pressed = false;
                invalidate();
                return true;
            default:
                return true;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        cancelAnim();
    }

    private void cancelAnim() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }

    private static int lerpColor(int from, int to, float t) {
        final float f = Math.max(0f, Math.min(1f, t));
        final int a = Math.round(lerp(((from >> 24) & 0xFF),
                ((to >> 24) & 0xFF), f));
        final int r = Math.round(lerp(((from >> 16) & 0xFF),
                ((to >> 16) & 0xFF), f));
        final int g = Math.round(lerp(((from >> 8) & 0xFF),
                ((to >> 8) & 0xFF), f));
        final int b = Math.round(lerp((from & 0xFF), (to & 0xFF), f));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private float dp(float v) {
        return Math.round(v * density);
    }
}
