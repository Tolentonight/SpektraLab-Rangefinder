package app.spektralab;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

/**
 * Phase 3 (polish): the physical shutter button, translated from the
 * HTML/CSS prototype (.shutter-btn).
 *
 * <p>Capsule chassis: a wide capsule (the centre deck cell's full width,
 * 62dp tall, radius 999px). Toy-dial chassis: a 68x68dp round disc.
 * Fill is the accent gradient (accent -&gt; accent-deep), text/ring in
 * shutter-text colour. No heavy border: the shape is defined by a hard
 * offset ledge in well colour ("0 5px 0"), a soft blurred shadow
 * ("0 10px 18px rgba(10,14,24,0.34)") and a top highlight
 * ("inset 0 2px 1px rgba(255,255,255,0.42)"). A 20dp inner ring (2dp
 * stroke, 0.78 opacity) with an 8dp centre dot marks the key.
 *
 * <p>Press: the button sinks (2.5dp, 3dp) in 85ms, the ledge shrinks to
 * 1dp, the soft shadow shrinks, the inner shade deepens ("inset 0 3px
 * 8px rgba(0,0,0,0.32)"), and a strong vibrator click fires (18ms
 * one-shot). On release it springs back (140ms, overshoot) and the
 * shutter fires. Fast capture skips the sink animation.
 */
public class ShutterButtonView extends View {

    public interface OnShutterListener {
        void onShutter();
    }

    private CameraSkin skin;
    private OnShutterListener listener;

    private boolean pressedState = false;
    private boolean fastCapture = false;
    private ValueAnimator pressAnimator;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public ShutterButtonView(Context context) {
        super(context);
        init();
    }

    public ShutterButtonView(Context context, AttributeSet attrs) {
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

    public void setOnShutterListener(OnShutterListener listener) {
        this.listener = listener;
    }

    /** Fast capture: skip the sink animation, fire at once. */
    public void setFastCapture(boolean fastCapture) {
        this.fastCapture = fastCapture;
    }

    private void strongClick() {
        final Vibrator vibrator = (Vibrator) getContext()
                .getSystemService(Context.VIBRATOR_SERVICE);
        if (vibrator == null || !vibrator.hasVibrator()) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(18,
                        VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                vibrator.vibrate(18);
            }
        } catch (Throwable ignored) {
        }
    }

    private void animatePress(boolean down) {
        final float density = getResources().getDisplayMetrics().density;
        if (pressAnimator != null) pressAnimator.cancel();
        final float tx = down ? density * 2.5f : 0f;
        final float ty = down ? density * 3f : 0f;
        pressAnimator = ValueAnimator.ofFloat(0f, 1f);
        pressAnimator.setDuration(down ? 85 : 140);
        pressAnimator.setInterpolator(down
                ? new DecelerateInterpolator()
                : new OvershootInterpolator(2f));
        final float fromX = getTranslationX();
        final float fromY = getTranslationY();
        pressAnimator.addUpdateListener(a -> {
            final float f = (Float) a.getAnimatedValue();
            setTranslationX(fromX + (tx - fromX) * f);
            setTranslationY(fromY + (ty - fromY) * f);
        });
        pressAnimator.start();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressedState = true;
                if (!fastCapture) animatePress(true);
                strongClick();
                invalidate();
                return true;
            case MotionEvent.ACTION_UP: {
                if (!pressedState) return false;
                pressedState = false;
                if (!fastCapture) animatePress(false);
                invalidate();
                if (listener != null) listener.onShutter();
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                pressedState = false;
                if (!fastCapture) animatePress(false);
                invalidate();
                return true;
            default:
                return super.onTouchEvent(event);
        }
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

        final RectF rect = new RectF(0, 0, w, h);
        final float radius = Math.min(w, h) / 2f;

        // 1. Hard offset ledge in well colour ("0 5px 0" / "0 1px 0").
        final float ledge = density * (pressedState ? 1f : 5f);
        paint.setShader(null);
        paint.clearShadowLayer();
        paint.setColor(s.well);
        final RectF ledgeRect = new RectF(rect);
        ledgeRect.offset(0, ledge);
        canvas.drawRoundRect(ledgeRect, radius, radius, paint);

        // 2. Soft shadow + accent gradient fill.
        paint.setShader(new LinearGradient(rect.left, rect.top,
                rect.left, rect.bottom, s.accent, s.accentDeep,
                Shader.TileMode.CLAMP));
        paint.setShadowLayer(density * (pressedState ? 6f : 10f),
                0, density * (pressedState ? 3f : 10f),
                pressedState ? 0x40101418 : 0x57101418);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.clearShadowLayer();
        paint.setShader(null);

        // 3. Top highlight ("inset 0 2px 1px rgba(255,255,255,0.42)").
        paint.setShader(new LinearGradient(rect.left, rect.top,
                rect.left, rect.top + rect.height() * 0.35f,
                0x6BFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setShader(null);

        // 4. Pressed: deepen the inner shade.
        if (pressedState) {
            paint.setShader(new LinearGradient(rect.left, rect.top,
                    rect.left, rect.top + rect.height() * 0.5f,
                    0x52000000, 0x00000000, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, radius, radius, paint);
            paint.setShader(null);
        }

        // 5. Inner ring (20dp, 2dp stroke, 0.78 opacity) + 8dp dot.
        final float cx = w / 2f;
        final float cy = h / 2f;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(density * 2f);
        paint.setColor(s.shutterText);
        paint.setAlpha(199);
        canvas.drawCircle(cx, cy, density * 10f, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setAlpha(255);
        canvas.drawCircle(cx, cy, density * 4f, paint);
    }
}
