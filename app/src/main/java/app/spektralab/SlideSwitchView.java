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
import android.view.animation.DecelerateInterpolator;

/**
 * Phase 3: a hardware slide switch with N positions.
 *
 * <p>A grooved track with one thumb that slides between labelled segments --
 * the physical toggle on a Teenage Engineering-style body. Tap a segment
 * to jump to it, or drag the thumb and let it snap to the nearest segment.
 * Every position change gives one light haptic tick
 * (HapticFeedbackConstants.VIRTUAL_KEY).
 *
 * <p>Used for: flash (3 positions: 关 / 自动 / 开), the engine toggle
 * (2: SpektraLab / Fotufilm), the settings toggles (2: 关 / 开), the grid
 * mode (3: 关 / 九宫格 / 黄金分割), metering (3: 矩阵 / 中央重点 / 点),
 * and -- in vertical mode -- the lens strip on the viewfinder's right edge
 * (3: 广 / 主 / 长).
 *
 * <p>Programmatic setPosition() never fires the listener; only the user's
 * tap or drag does. That keeps the activity's sync pass from echoing back
 * into itself.
 */
public class SlideSwitchView extends View {

    public interface OnPositionChangeListener {
        void onPositionChanged(int position);
    }

    private final String[] labels;
    private final boolean vertical;
    private CameraSkin skin = CameraSkin.of(CameraSkin.Theme.HAZE,
            CameraSkin.Chassis.CAPSULE);
    private OnPositionChangeListener listener;

    private int position = 0;
    /** Thumb centre along the track, in px (animated). */
    private float thumbPos = -1f;
    private ValueAnimator thumbAnimator;

    private boolean dragging = false;
    private float downCoord;
    private float dragStartThumb;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    public SlideSwitchView(Context context, String[] labels, boolean vertical) {
        super(context);
        this.labels = labels.clone();
        this.vertical = vertical;
        init();
    }

    public SlideSwitchView(Context context, AttributeSet attrs) {
        super(context, attrs);
        this.labels = new String[]{"关", "开"};
        this.vertical = false;
        init();
    }

    private void init() {
        setClickable(true);
    }

    public void setSkin(CameraSkin skin) {
        if (skin != null) this.skin = skin;
        invalidate();
    }

    public void setOnPositionChangeListener(OnPositionChangeListener listener) {
        this.listener = listener;
    }

    public int getPosition() {
        return position;
    }

    public int getCount() {
        return labels.length;
    }

    /** Set the position. Never fires the listener. */
    public void setPosition(int pos, boolean animate) {
        final int next = Math.max(0, Math.min(labels.length - 1, pos));
        position = next;
        if (thumbAnimator != null) {
            thumbAnimator.cancel();
            thumbAnimator = null;
        }
        final float target = centreFor(position);
        if (!animate || thumbPos < 0f) {
            thumbPos = target;
            invalidate();
            return;
        }
        final float from = thumbPos;
        thumbAnimator = ValueAnimator.ofFloat(from, target);
        thumbAnimator.setDuration(150);
        thumbAnimator.setInterpolator(new DecelerateInterpolator());
        thumbAnimator.addUpdateListener(a -> {
            thumbPos = (Float) a.getAnimatedValue();
            invalidate();
        });
        thumbAnimator.start();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.45f);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    /** Track length along the switch's axis, in px. */
    private float trackLen() {
        return vertical ? getHeight() : getWidth();
    }

    /** Centre of segment i along the axis, in px. The track rect is inset
     *  2dp on each side, so the centres live inside that inset. */
    private float centreFor(int i) {
        final float len = trackLen() - dp(4);
        final float seg = len / labels.length;
        return dp(2) + seg * i + seg / 2f;
    }

    /** Segment index under a coordinate along the axis. */
    private int segmentAt(float coord) {
        final float len = trackLen() - dp(4);
        final float seg = len / labels.length;
        int i = (int) ((coord - dp(2)) / seg);
        if (i < 0) i = 0;
        if (i >= labels.length) i = labels.length - 1;
        return i;
    }

    private void commit(int next) {
        if (next == position) {
            setPosition(next, true);
            return;
        }
        position = next;
        setPosition(next, true);
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (listener != null) listener.onPositionChanged(next);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        final float coord = vertical ? event.getY() : event.getX();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (thumbAnimator != null) {
                    thumbAnimator.cancel();
                    thumbAnimator = null;
                }
                dragging = false;
                downCoord = coord;
                dragStartThumb = thumbPos < 0f ? centreFor(position) : thumbPos;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(coord - downCoord) > dp(8)) dragging = true;
                if (dragging) {
                    final float len = trackLen() - dp(4);
                    final float seg = len / labels.length;
                    thumbPos = Math.max(dp(2) + seg / 2f,
                            Math.min(dp(2) + len - seg / 2f,
                                    dragStartThumb + (coord - downCoord)));
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    commit(segmentAt(thumbPos));
                } else {
                    commit(segmentAt(coord));
                }
                dragging = false;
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
        // The thumb lives on its segment unless the user is dragging it
        // or an animation is moving it. This also repairs a thumb that
        // was positioned before layout (width 0) -- setPosition can run
        // before the first measure, and the thumb would otherwise stay
        // at the pre-layout coordinate.
        if (thumbAnimator == null && !dragging) thumbPos = centreFor(position);

        final float radius = dp(9);
        rect.set(dp(2), dp(2), w - dp(2), h - dp(2));

        // Track: dark groove with a light bottom edge.
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(null);
        paint.setColor(skin.toggleTrack);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));
        paint.setColor(skin.groove);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setStyle(Paint.Style.FILL);
        // Inner top shade: the groove depth.
        final LinearGradient shade = vertical
                ? new LinearGradient(0, rect.top, dp(6), rect.top,
                new int[]{0x40000000, 0x00000000}, null, Shader.TileMode.CLAMP)
                : new LinearGradient(0, rect.top, 0, rect.top + dp(6),
                new int[]{0x40000000, 0x00000000}, null, Shader.TileMode.CLAMP);
        paint.setShader(shade);
        if (vertical) {
            canvas.drawRect(rect.left, rect.top, rect.left + dp(6), rect.bottom, paint);
        } else {
            canvas.drawRect(rect.left, rect.top, rect.right, rect.top + dp(6), paint);
        }
        paint.setShader(null);

        // Segment dividers.
        paint.setColor(skin.groove);
        paint.setStrokeWidth(dp(1));
        final int n = labels.length;
        for (int i = 1; i < n; i++) {
            if (vertical) {
                final float y = rect.top + (rect.height() / n) * i;
                canvas.drawLine(rect.left + dp(6), y, rect.right - dp(6), y, paint);
            } else {
                final float x = rect.left + (rect.width() / n) * i;
                canvas.drawLine(x, rect.top + dp(6), x, rect.bottom - dp(6), paint);
            }
        }

        // Thumb: accent block with a vertical gradient, top highlight and
        // a soft drop shadow.
        final float segLen = trackLen() / n;
        final float pad = dp(3);
        final RectF thumb = vertical
                ? new RectF(rect.left + pad, thumbPos - segLen / 2f + pad,
                rect.right - pad, thumbPos + segLen / 2f - pad)
                : new RectF(thumbPos - segLen / 2f + pad, rect.top + pad,
                thumbPos + segLen / 2f - pad, rect.bottom - pad);
        // Drop shadow: the same shape, offset down-right, translucent black.
        paint.setColor(0x55000000);
        final RectF shadow = new RectF(thumb);
        shadow.offset(dp(1.5f), dp(2));
        canvas.drawRoundRect(shadow, dp(7), dp(7), paint);
        final LinearGradient thumbGrad = new LinearGradient(0, thumb.top, 0, thumb.bottom,
                new int[]{skin.toggleThumb, skin.accentDark},
                null, Shader.TileMode.CLAMP);
        paint.setShader(thumbGrad);
        canvas.drawRoundRect(thumb, dp(7), dp(7), paint);
        paint.setShader(null);
        // Top highlight line on the thumb.
        paint.setColor(0x55FFFFFF);
        paint.setStrokeWidth(dp(1));
        if (vertical) {
            canvas.drawLine(thumb.left + dp(6), thumb.top + dp(2),
                    thumb.right - dp(6), thumb.top + dp(2), paint);
        } else {
            canvas.drawLine(thumb.left + dp(6), thumb.top + dp(2),
                    thumb.right - dp(6), thumb.top + dp(2), paint);
        }

        // Labels: unselected segments in dim text, the selected one on the
        // thumb in accent text.
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(dp(12));
        for (int i = 0; i < n; i++) {
            final float c = centreFor(i);
            if (i == position) continue;
            paint.setColor(skin.textDim);
            paint.setFakeBoldText(false);
            if (vertical) {
                canvas.drawText(labels[i], w / 2f, c + dp(4), paint);
            } else {
                canvas.drawText(labels[i], c, h / 2f + dp(4), paint);
            }
        }
        paint.setColor(skin.accentText);
        paint.setFakeBoldText(true);
        if (vertical) {
            canvas.drawText(labels[position], w / 2f, thumbPos + dp(4), paint);
        } else {
            canvas.drawText(labels[position], thumbPos, h / 2f + dp(4), paint);
        }
        paint.setFakeBoldText(false);
    }
}
