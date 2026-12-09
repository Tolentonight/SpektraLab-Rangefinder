package app.spektralab;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;

/**
 * Phase 3: the physical shutter button.
 *
 * <p>A high-saturation hardware key -- a big capsule on the Capsule
 * chassis, a big round button on the ToyDial chassis -- drawn with plain
 * Canvas: a soft drop shadow, a domed vertical gradient body, a top
 * highlight, and a bottom inner shadow. Real press physics: on finger
 * down the button sinks 2.5dp down-right, the outer shadow shrinks, the
 * inner shadow deepens, and one crisp strong vibration fires; on release
 * it springs back with a slight overshoot and the shutter fires.
 *
 * <p>The vibration is a direct Vibrator one-shot (18 ms, default
 * amplitude) -- performHapticFeedback's constants are all light taps,
 * and a shutter wants a real click. On API < 26 the legacy vibrate(ms)
 * is used.
 *
 * <p>Fast capture (CameraSettings fast capture): the press animation is
 * skipped -- the button still sinks instantly and fires on release, but
 * no animator runs, so the capture path starts at once.
 */
public class ShutterButtonView extends View {

    /** Physical sink depth, in dp (the spec's 2.5dp). */
    private static final float SINK_DP = 2.5f;

    public interface OnShutterListener {
        void onShutter();
    }

    private CameraSkin skin = CameraSkin.of(CameraSkin.Theme.HAZE,
            CameraSkin.Chassis.CAPSULE);
    private OnShutterListener listener;
    private boolean fastCapture = false;

    private boolean pressed = false;
    /** Current sink, 0..SINK_DP in dp. */
    private float sink = 0f;
    private ValueAnimator sinkAnimator;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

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
    }

    public void setSkin(CameraSkin skin) {
        if (skin != null) this.skin = skin;
        invalidate();
    }

    public void setOnShutterListener(OnShutterListener listener) {
        this.listener = listener;
    }

    public void setFastCapture(boolean fastCapture) {
        this.fastCapture = fastCapture;
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private void animateSink(float target, long duration, boolean overshoot) {
        if (sinkAnimator != null) {
            sinkAnimator.cancel();
            sinkAnimator = null;
        }
        if (fastCapture || duration <= 0) {
            sink = target;
            invalidate();
            return;
        }
        sinkAnimator = ValueAnimator.ofFloat(sink, target);
        sinkAnimator.setDuration(duration);
        if (overshoot) {
            sinkAnimator.setInterpolator(new OvershootInterpolator(2f));
        }
        sinkAnimator.addUpdateListener(a -> {
            sink = (Float) a.getAnimatedValue();
            invalidate();
        });
        sinkAnimator.start();
    }

    /** One crisp strong click. */
    private void buzz() {
        try {
            final Vibrator vibrator =
                    (Vibrator) getContext().getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator == null || !vibrator.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(
                        18, VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                vibrator.vibrate(18);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = true;
                animateSink(SINK_DP, 70, false);
                buzz();
                return true;
            case MotionEvent.ACTION_UP:
                if (!pressed) return false;
                pressed = false;
                animateSink(0f, 140, true);
                if (listener != null) listener.onShutter();
                return true;
            case MotionEvent.ACTION_CANCEL:
                pressed = false;
                animateSink(0f, 140, true);
                return true;
            default:
                return false;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        final int w = getWidth();
        final int h = getHeight();
        if (w <= 0 || h <= 0) return;
        final boolean circle = skin.shutterIsCircle();

        // The button's shape, inset for its shadow.
        final float inset = dp(6);
        rect.set(inset, inset, w - inset, h - inset);
        final float radius = circle
                ? Math.min(rect.width(), rect.height()) / 2f
                : rect.height() / 2f;

        // Outer shadow: the same shape, offset down, translucent black.
        // It shrinks as the button sinks (pressed = less shadow).
        final float shadowAlpha = pressed ? 0.18f : 0.38f;
        final float shadowDy = pressed ? dp(1.5f) : dp(4);
        paint.setShader(null);
        paint.setColor(0xFF000000);
        paint.setAlpha((int) (255 * shadowAlpha));
        final RectF shadowRect = new RectF(rect);
        shadowRect.offset(dp(1), shadowDy);
        canvas.drawRoundRect(shadowRect, radius, radius, paint);
        paint.setAlpha(255);

        // Body, sunk down-right by the press.
        canvas.save();
        canvas.translate(dp(sink), dp(sink));
        final Path clip = new Path();
        clip.addRoundRect(rect, radius, radius, Path.Direction.CW);
        canvas.clipPath(clip);
        final LinearGradient bodyGrad = new LinearGradient(
                0, rect.top, 0, rect.bottom,
                new int[]{skin.shutterLight, skin.shutter, skin.shutterDark},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
        paint.setShader(bodyGrad);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setShader(null);
        // Top highlight: a soft white wash over the top third.
        final LinearGradient hi = new LinearGradient(0, rect.top, 0,
                rect.top + rect.height() * 0.4f,
                new int[]{0x66FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP);
        paint.setShader(hi);
        canvas.drawRect(rect, paint);
        paint.setShader(null);
        // Bottom inner shadow: dark at the bottom, deeper when pressed.
        final float innerAlpha = pressed ? 0.5f : 0.28f;
        final LinearGradient lo = new LinearGradient(0,
                rect.bottom - rect.height() * 0.4f, 0, rect.bottom,
                new int[]{0x00000000, (int) (255 * innerAlpha) << 24},
                null, Shader.TileMode.CLAMP);
        paint.setShader(lo);
        canvas.drawRect(rect, paint);
        paint.setShader(null);
        canvas.restore();

        // Edge: a thin groove outline around the body.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));
        paint.setColor(skin.groove);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setStyle(Paint.Style.FILL);

        // Capsule chassis: a small white dot in the centre, the shutter's
        // tell-tale (reference image 1). The round toy shutter stays clean.
        if (!circle) {
            paint.setColor(0xE6FFFFFF);
            canvas.drawCircle(w / 2f, h / 2f, dp(5), paint);
        }
    }
}
