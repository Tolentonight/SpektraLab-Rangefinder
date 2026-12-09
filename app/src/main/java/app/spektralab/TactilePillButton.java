package app.spektralab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.animation.OvershootInterpolator;
import android.widget.TextView;

/**
 * Phase 3 (polish): a tactile pill button, translated from the
 * HTML/CSS prototype (.tactile-btn).
 *
 * <p>A TextView that draws the tactile background itself (via
 * {@link TactileStyle#drawRaised}): surface gradient, hard offset
 * ledge, soft shadow, 1px light hairline, top highlight. On press the
 * button sinks (2.5dp, 2.5dp) with the shadow shrinking and the inner
 * shade deepening (prototype translate(2.5px, 2.5px), 90-95ms,
 * cubic-bezier(0.22, 1, 0.36, 1)), springs back on release, and fires
 * one light haptic tick. Used for the flash pill, the settings pill,
 * the sheet "完成/关闭" buttons and the settings chips.
 */
public class TactilePillButton extends TextView {

    private CameraSkin skin;
    private boolean pressedState = false;

    public TactilePillButton(Context context) {
        super(context);
        init();
    }

    public TactilePillButton(Context context, AttributeSet attrs) {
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

    /** Fill with the accent gradient (selected chip / primary action). */
    public void setAccentFill(boolean accentFill) {
        this.accentFill = accentFill;
        invalidate();
    }

    private boolean accentFill = false;

    @Override
    protected void onDraw(Canvas canvas) {
        final CameraSkin s = skin;
        if (s != null) {
            final float density = getResources().getDisplayMetrics().density;
            final RectF rect = new RectF(0, 0, getWidth(), getHeight());
            final float radius = Math.min(rect.width(), rect.height()) / 2f;
            TactileStyle.drawRaised(canvas, rect, radius, density, s,
                    accentFill ? s.accent : s.surface,
                    accentFill ? s.accentDeep : s.surface,
                    pressedState, false);
        }
        super.onDraw(canvas);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        final float density = getResources().getDisplayMetrics().density;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressedState = true;
                animate().translationX(density * 2.5f)
                        .translationY(density * 2.5f)
                        .setDuration(90)
                        .setInterpolator(
                                new android.view.animation.DecelerateInterpolator())
                        .start();
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                invalidate();
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                pressedState = false;
                animate().translationX(0f).translationY(0f)
                        .setDuration(140)
                        .setInterpolator(new OvershootInterpolator(2f))
                        .start();
                invalidate();
                break;
            default:
                break;
        }
        return super.onTouchEvent(event);
    }
}
