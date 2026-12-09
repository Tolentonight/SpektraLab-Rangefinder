package app.spektralab;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;

/**
 * Phase 3 (polish): the dual render-engine switcher, translated from
 * the HTML/CSS prototype (.engine-track + .engine-thumb).
 *
 * <p>A pill track (well colour + inner recess + 1px light hairline)
 * with a sliding thumb (accent -&gt; accent-deep gradient, soft shadow,
 * top highlight). The thumb slides with a spring (0.24s, overshoot,
 * prototype cubic-bezier(0.34, 1.35, 0.64, 1)). Labels are 11sp bold;
 * the selected label sits on the thumb in shutter-text colour, the
 * other in secondary text colour. Tap a side to switch, or drag the
 * thumb and release to snap. One light haptic tick per switch.
 *
 * <p>Position 0 = SpektraLab, 1 = Fotufilm. {@link #setPosition} never
 * fires the listener (programmatic sync cannot echo).
 */
public class EngineSwitchView extends View {

    public interface OnPositionChangeListener {
        void onPositionChanged(int position);
    }

    private CameraSkin skin;
    private OnPositionChangeListener listener;

    private int position = 0;
    /** Thumb centre as a fraction of the track (0 = left, 1 = right). */
    private float thumbFrac = 0f;
    private ValueAnimator thumbAnimator;
    private boolean dragging = false;
    private float dragStartX = 0f;
    private float dragStartFrac = 0f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public EngineSwitchView(Context context) {
        super(context);
        init();
    }

    public EngineSwitchView(Context context, AttributeSet attrs) {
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

    public void setOnPositionChangeListener(OnPositionChangeListener l) {
        this.listener = l;
    }

    public int getPosition() {
        return position;
    }

    public void setPosition(int pos, boolean animate) {
        final int next = pos == 1 ? 1 : 0;
        position = next;
        if (thumbAnimator != null) {
            thumbAnimator.cancel();
            thumbAnimator = null;
        }
        if (animate) {
            animateThumbTo(next);
        } else {
            thumbFrac = next;
            invalidate();
        }
    }

    private void animateThumbTo(float target) {
        if (thumbAnimator != null) thumbAnimator.cancel();
        thumbAnimator = ValueAnimator.ofFloat(thumbFrac, target);
        thumbAnimator.setDuration(240);
        thumbAnimator.setInterpolator(new OvershootInterpolator(1.2f));
        thumbAnimator.addUpdateListener(a -> {
            thumbFrac = (Float) a.getAnimatedValue();
            invalidate();
        });
        thumbAnimator.start();
    }

    private void commit(int next) {
        if (next == position) {
            animateThumbTo(next);
            return;
        }
        position = next;
        animateThumbTo(next);
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (listener != null) listener.onPositionChanged(next);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        final float density = getResources().getDisplayMetrics().density;
        final float pad = density * 3f;
        final float trackW = getWidth() - pad * 2;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragging = true;
                dragStartX = event.getX();
                dragStartFrac = thumbFrac;
                if (thumbAnimator != null) {
                    thumbAnimator.cancel();
                    thumbAnimator = null;
                }
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (!dragging) return false;
                final float dx = event.getX() - dragStartX;
                thumbFrac = Math.max(0f, Math.min(1f,
                        dragStartFrac + dx / Math.max(1f, trackW / 2f)));
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (!dragging) return false;
                dragging = false;
                getParent().requestDisallowInterceptTouchEvent(false);
                if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                    animateThumbTo(position);
                    return true;
                }
                // Tap without a drag: the tapped half wins.
                final float dx = event.getX() - dragStartX;
                final int next;
                if (Math.abs(dx) < density * 8f) {
                    next = event.getX() < getWidth() / 2f ? 0 : 1;
                } else {
                    next = thumbFrac >= 0.5f ? 1 : 0;
                }
                commit(next);
                return true;
            }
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

        final RectF track = new RectF(0, 0, w, h);
        final float trackR = h / 2f;
        TactileStyle.drawWell(canvas, track, trackR, density, s);

        // Thumb: half the track minus the 3dp padding, sliding.
        final float pad = density * 3f;
        final float thumbW = (w - pad * 2) / 2f;
        final float thumbL = pad + thumbFrac * thumbW;
        final RectF thumb = new RectF(thumbL, pad,
                thumbL + thumbW, h - pad);
        final float thumbR = thumb.height() / 2f;
        paint.setShader(new LinearGradient(thumb.left, thumb.top,
                thumb.left, thumb.bottom, s.accent, s.accentDeep,
                Shader.TileMode.CLAMP));
        paint.setShadowLayer(density * 6f, 0, density * 2f, 0x47000000);
        canvas.drawRoundRect(thumb, thumbR, thumbR, paint);
        paint.clearShadowLayer();
        paint.setShader(null);
        // Thumb top highlight.
        paint.setShader(new LinearGradient(thumb.left, thumb.top,
                thumb.left, thumb.top + thumb.height() * 0.5f,
                0x73FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(thumb, thumbR, thumbR, paint);
        paint.setShader(null);

        // Labels: selected on the thumb (shutter text), other dim.
        paint.setTextSize(density * 11f);
        paint.setFakeBoldText(true);
        paint.setTextAlign(Paint.Align.CENTER);
        final float cy = h / 2f + density * 4f;
        final float leftCx = pad + thumbW / 2f;
        final float rightCx = pad + thumbW + thumbW / 2f;
        paint.setColor(position == 0 ? s.shutterText : s.textDim);
        canvas.drawText("SpektraLab", leftCx, cy, paint);
        paint.setColor(position == 1 ? s.shutterText : s.textDim);
        canvas.drawText("Fotufilm", rightCx, cy, paint);
        paint.setFakeBoldText(false);
    }
}
