package app.spektralab;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.animation.OvershootInterpolator;

/**
 * Phase 3 (polish): the hardware toggle pill used in the settings
 * sheet, translated from the HTML/CSS prototype (.hw-switch).
 *
 * <p>46x26dp pill. Off: well colour + inner recess. On: accent colour.
 * The knob is a 20dp white circle with a soft shadow; it slides 0 -&gt;
 * 20dp with a spring (0.2s, overshoot, prototype
 * cubic-bezier(0.34, 1.35, 0.64, 1)). Tap to toggle; one light haptic
 * tick per change. {@link #setOn} never fires the listener
 * (programmatic sync cannot echo).
 */
public class HwSwitchView extends View {

    public interface OnCheckedChangeListener {
        void onCheckedChanged(boolean on);
    }

    private CameraSkin skin;
    private OnCheckedChangeListener listener;

    private boolean on = false;
    /** Knob offset in dp (0 = off, 20 = on). */
    private float knobDp = 0f;
    private ValueAnimator knobAnimator;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public HwSwitchView(Context context) {
        super(context);
        init();
    }

    public HwSwitchView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        setClickable(true);
        setFocusable(true);
    }

    public void setSkin(CameraSkin skin) {
        this.skin = skin;
        invalidate();
    }

    public void setOnCheckedChangeListener(OnCheckedChangeListener l) {
        this.listener = l;
    }

    public boolean isOn() {
        return on;
    }

    public void setOn(boolean on, boolean animate) {
        this.on = on;
        if (knobAnimator != null) {
            knobAnimator.cancel();
            knobAnimator = null;
        }
        if (animate) {
            animateKnobTo(on ? 20f : 0f);
        } else {
            knobDp = on ? 20f : 0f;
            invalidate();
        }
    }

    private void animateKnobTo(float target) {
        if (knobAnimator != null) knobAnimator.cancel();
        knobAnimator = ValueAnimator.ofFloat(knobDp, target);
        knobAnimator.setDuration(200);
        knobAnimator.setInterpolator(new OvershootInterpolator(1.2f));
        knobAnimator.addUpdateListener(a -> {
            knobDp = (Float) a.getAnimatedValue();
            invalidate();
        });
        knobAnimator.start();
    }

    @Override
    public boolean performClick() {
        final boolean next = !on;
        on = next;
        animateKnobTo(next ? 20f : 0f);
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (listener != null) listener.onCheckedChanged(next);
        return super.performClick();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        final CameraSkin s = skin;
        if (s == null) return;
        final float density = getResources().getDisplayMetrics().density;
        final float w = getWidth();
        final float h = getHeight();
        if (w <= 0 || h <= 0) return;

        final RectF track = new RectF(0, 0, w, h);
        final float trackR = h / 2f;
        if (on) {
            // On: accent fill, soft shadow, top highlight.
            paint.setColor(s.accent);
            paint.setShadowLayer(density * 4f, 0, density * 2f, 0x40000000);
            canvas.drawRoundRect(track, trackR, trackR, paint);
            paint.clearShadowLayer();
        } else {
            TactileStyle.drawWell(canvas, track, trackR, density, s);
        }

        // Knob: 20dp white circle, 2dp padding from the track edge.
        final float pad = density * 2f;
        final float knobR = density * 10f;
        final float knobCx = pad + knobR + knobDp * density;
        final float knobCy = h / 2f;
        paint.setColor(0xFFFFFFFF);
        paint.setShadowLayer(density * 4f, 0, density * 2f, 0x59000000);
        canvas.drawCircle(knobCx, knobCy, knobR, paint);
        paint.clearShadowLayer();
        // Knob top highlight.
        paint.setColor(0x33FFFFFF);
        canvas.drawCircle(knobCx, knobCy - density * 3f,
                knobR * 0.55f, paint);
    }
}
