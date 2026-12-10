package app.spektralab;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * Phase 4: the physical shutter key -- the prototype's 64dp circle
 * (3dp shutter-ring border, shutter-core disc, a 1dp white micro-ring
 * inset 6dp). Pressing sinks it 2.5dp down-right with a 0.96 scale and
 * a shrinking shadow, then it springs back; the haptic fires on press
 * down, the shutter itself on release (still inside, 12dp tolerance).
 * No shadow layer: the drop shadow is a translucent dark circle behind
 * the key. Colours come from the skin (Leica red, Forest pale yellow,
 * Haze dark).
 */
public class TactileShutterView extends View {

    public interface OnShutterListener {
        void onShutter();
    }

    private static final float SIZE_DP = 64f;
    private static final float RING_DP = 3f;
    private static final float MICRO_INSET_DP = 6f;
    private static final float PRESSED_SCALE = 0.96f;
    private static final float PRESS_DP = 2.5f;
    private static final float TOLERANCE_DP = 12f;
    private static final long ANIM_MS = 80L;

    private TactileTheme theme;
    private OnShutterListener listener;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private boolean pressed;
    private float discScale = 1f;
    private ValueAnimator scaleAnimator;

    public TactileShutterView(Context context) {
        super(context);
        theme = TactileTheme.load(context);
        setClickable(true);
        paint.setStyle(Paint.Style.FILL);
    }

    public void setTheme(TactileTheme t) {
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
        final int size = (int) dp(SIZE_DP);
        setMeasuredDimension(resolveSize(size, widthMeasureSpec),
                resolveSize(size, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final TactileTheme t = theme;
        final float cx = getWidth() / 2f;
        final float cy = getHeight() / 2f;
        final float outerR = dp(SIZE_DP) / 2f;
        // Hard clip: nothing in this view may draw outside its own
        // bounds. The first build's shadow circle was 1.02x the key
        // and offset 2.5dp down, so it stuck 3.1dp past the bottom
        // edge and the deck cut it off flat -- the "dirty bottom
        // edge" on device.
        canvas.save();
        canvas.clipRect(0, 0, getWidth(), getHeight());
        // Drop shadow: a soft translucent disc below the key,
        // smaller than the key and faint while pressed. It must
        // stay fully inside the view: 0.95x radius + 1.5dp offset
        // ends at 63.9dp in the 64dp view. The first build never
        // set an alpha here, so the "shadow" was a fully opaque
        // dark disc smudging the key's bottom half.
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(t.shadowDark);
        paint.setAlpha(60);
        final float shadowR = outerR * (pressed ? 0.94f : 0.95f);
        canvas.drawCircle(cx, cy + dp(pressed ? 1f : 1.5f), shadowR,
                paint);
        paint.setAlpha(255);
        // Outer ring: 3dp shutter-ring stroke.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(RING_DP));
        paint.setColor(t.shutterRing);
        canvas.drawCircle(cx, cy, outerR - dp(RING_DP) / 2f, paint);
        // Core disc, scaled while pressed.
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(t.shutterCore);
        canvas.drawCircle(cx, cy,
                (outerR - dp(RING_DP)) * discScale, paint);
        // Inner micro-ring: 1dp white at 16% alpha, inset 6dp.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, dp(1)));
        paint.setColor(0x29FFFFFF);
        canvas.drawCircle(cx, cy,
                (outerR - dp(MICRO_INSET_DP)) * discScale, paint);
        canvas.restore();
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
                setTranslationX(dp(PRESS_DP));
                setTranslationY(dp(PRESS_DP));
                animateDiscScale(PRESSED_SCALE);
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (pressed && dist > toleranceR) {
                    pressed = false;
                    setTranslationX(0f);
                    setTranslationY(0f);
                    animateDiscScale(1f);
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP: {
                final boolean fire = pressed && dist <= toleranceR;
                pressed = false;
                setTranslationX(0f);
                setTranslationY(0f);
                animateDiscScale(1f);
                invalidate();
                if (fire) {
                    performClick();
                    if (listener != null) listener.onShutter();
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                pressed = false;
                setTranslationX(0f);
                setTranslationY(0f);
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
        scaleAnimator.addUpdateListener(a -> {
            discScale = (float) a.getAnimatedValue();
            invalidate();
        });
        scaleAnimator.start();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
