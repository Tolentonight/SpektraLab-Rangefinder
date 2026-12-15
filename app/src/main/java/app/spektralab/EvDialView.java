package app.spektralab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * Phase 4: the EV dial -- the prototype's horizontal tick wheel
 * (36dp tall, 11dp radius, inset track). One tick per EV step
 * (15 steps, -2.0 .. +2.0); the ends and the centre tick are taller
 * and in the accent colour. A 14dp active indicator glides across the
 * track to the current step.
 *
 * <p>Drag 14dp per step with snap and a light vibration per step; a
 * tap jumps to the nearest tick. The indicator's travel is the full
 * track width (the prototype's CSS translateX((ev/2)*42%) moves the
 * indicator by only a few pixels, which reads as a bug, so the
 * indicator here travels proportionally from the first to the last
 * tick). Disabled (manual exposure) dims the dial and ignores input.
 * Console 2001: the track is a carbon knurled wheel (stripes shift
 * with the value), ticks are pale periwinkle, and the index is an
 * amber triangle over the current tick.
 */
public class EvDialView extends View {

    /** Fired only from user drags/taps, never from {@link #setIndex}. */
    public interface OnValueChangeListener {
        void onValueChange(int index, float ev);
    }

    private static final float HEIGHT_DP = 36f;
    private static final float RADIUS_DP = 11f;
    private static final float PAD_DP = 10f;
    private static final float TICK_DP = 14f;
    private static final float MINOR_TICK_DP = 12f;
    private static final float MAJOR_TICK_DP = 20f;
    private static final float INDICATOR_DP = 14f;
    private static final float TAP_SLOP_DP = 8f;

    private TactileTheme theme;
    private float[] steps = CameraSettings.EV_STEPS;
    private int index = 7;
    private OnValueChangeListener listener;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint indicatorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();

    private float downX;
    private int downIndex;
    private boolean dragging;

    public EvDialView(Context context) {
        super(context);
        theme = TactileTheme.load(context);
        setClickable(true);
    }

    public void setTheme(TactileTheme t) {
        if (t == null) return;
        theme = t;
        invalidate();
    }

    /** The EV steps this dial snaps to (a copy). */
    public void setSteps(float[] steps) {
        if (steps == null || steps.length == 0) return;
        this.steps = steps.clone();
        if (index >= this.steps.length) index = this.steps.length - 1;
        invalidate();
    }

    /** Set without firing the listener. */
    public void setIndex(int index) {
        final int clamped = Math.max(0,
                Math.min(index, steps.length - 1));
        if (this.index != clamped) {
            this.index = clamped;
            invalidate();
        }
    }

    /** Set by EV value (nearest step), without firing the listener. */
    public void setValue(float ev) {
        int best = 0;
        float bestDiff = Float.MAX_VALUE;
        for (int i = 0; i < steps.length; i++) {
            final float d = Math.abs(steps[i] - ev);
            if (d < bestDiff) {
                bestDiff = d;
                best = i;
            }
        }
        setIndex(best);
    }

    public int getIndex() {
        return index;
    }

    public float getValue() {
        return steps[index];
    }

    public void setOnValueChangeListener(OnValueChangeListener l) {
        listener = l;
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.38f);
    }

    /** The x of a tick's centre. */
    private float tickX(int i) {
        final float w = getWidth();
        final float pad = dp(PAD_DP);
        if (steps.length <= 1) return w / 2f;
        return pad + (w - 2 * pad) * i / (steps.length - 1);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(resolveSize((int) dp(120), widthMeasureSpec),
                resolveSize((int) dp(HEIGHT_DP), heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final TactileTheme t = theme;
        final float w = getWidth();
        final float h = getHeight();
        if (w <= 0 || h <= 0 || steps.length == 0) return;
        final float radius = dp(RADIUS_DP);
        final float density = getResources().getDisplayMetrics().density;
        // Track: panel fill, darker top edge, lighter bottom edge
        // (Console 2001: carbon knurled wheel, stripes below).
        tmpRect.set(0, 0, w, h);
        if (t.console2001) {
            Console2001Drawable.drawCarbon(canvas, tmpRect, radius,
                    density, Console2001Drawable.variantOf(t));
            // Knurling: vertical light/dark stripes whose phase
            // follows the value, so the wheel reads as turning.
            canvas.save();
            final android.graphics.Path wheelClip =
                    new android.graphics.Path();
            wheelClip.addRoundRect(tmpRect, radius, radius,
                    android.graphics.Path.Direction.CW);
            canvas.clipPath(wheelClip);
            edgePaint.setStrokeWidth(dp(2f));
            final float phase = (index * dp(3f)) % dp(9f);
            for (float x = -dp(9f) + phase; x < w; x += dp(9f)) {
                edgePaint.setColor(0x40FFFFFF);
                canvas.drawLine(x, 0, x, h, edgePaint);
                edgePaint.setColor(0x66000000);
                canvas.drawLine(x + dp(2f), 0, x + dp(2f), h, edgePaint);
            }
            canvas.restore();
        } else {
            trackPaint.setColor(t.surfaceContainer);
            canvas.drawRoundRect(tmpRect, radius, radius, trackPaint);
        }
        edgePaint.setColor(t.console2001 ? 0x00000000 : t.shadowDark);
        edgePaint.setStrokeWidth(Math.max(1f, dp(1.5f)));
        // The edge lines must end where the corner curve begins
        // (x = radius): the old 6dp inset let the line ends float
        // outside the rounded corners, past the curve.
        canvas.drawLine(radius, dp(1.5f), w - radius, dp(1.5f), edgePaint);
        edgePaint.setColor(t.console2001 ? 0x00000000 : t.shadowLight);
        canvas.drawLine(radius, h - dp(1.5f), w - radius, h - dp(1.5f),
                edgePaint);
        // Ticks: ends and centre are major (taller, accent).
        tickPaint.setStrokeWidth(dp(2));
        tickPaint.setStrokeCap(Paint.Cap.ROUND);
        final float cy = h / 2f;
        for (int i = 0; i < steps.length; i++) {
            final boolean major = i == 0 || i == steps.length - 1
                    || i == steps.length / 2;
            final float len = dp(major ? MAJOR_TICK_DP : MINOR_TICK_DP);
            tickPaint.setColor(t.console2001
                    ? (major ? t.retroPale()
                            : 0x80D5DDF9)
                    : major ? t.accent
                            : TactileTheme.alpha(t.onSurfaceVariant,
                                    0.45f));
            final float x = tickX(i);
            canvas.drawLine(x, cy - len / 2f, x, cy + len / 2f, tickPaint);
        }
        // Indicator: 14dp wide, active fill, over the current tick.
        final float cx = tickX(index);
        final float half = dp(INDICATOR_DP) / 2f;
        final float top = dp(3);
        final float bottom = h - dp(3);
        tmpRect.set(Math.max(dp(3), cx - half), top,
                Math.min(w - dp(3), cx + half), bottom);
        if (t.console2001) {
            // Amber index triangle over the current tick (the
            // wayfinding mark); the carbon wheel needs no block.
            indicatorPaint.setColor(t.retroWayfinding());
            indicatorPaint.setShadowLayer(dp(4f), 0f, 0f,
                    t.retroWayfinding());
            final android.graphics.Path tri =
                    new android.graphics.Path();
            tri.moveTo(cx - dp(6f), dp(1f));
            tri.lineTo(cx + dp(6f), dp(1f));
            tri.lineTo(cx, dp(9f));
            tri.close();
            canvas.drawPath(tri, indicatorPaint);
            indicatorPaint.clearShadowLayer();
        } else {
            indicatorPaint.setColor(t.panelActive);
            canvas.drawRoundRect(tmpRect, dp(6), dp(6), indicatorPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        final float x = e.getX();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = x;
                downIndex = index;
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (Math.abs(x - downX) > dp(TAP_SLOP_DP)) dragging = true;
                if (!dragging) return true;
                final int stepsMoved = Math.round(
                        (x - downX) / dp(TICK_DP));
                final int next = Math.max(0, Math.min(steps.length - 1,
                        downIndex + stepsMoved));
                if (next != index) {
                    index = next;
                    invalidate();
                    performHapticFeedback(
                            HapticFeedbackConstants.VIRTUAL_KEY);
                    if (listener != null) {
                        listener.onValueChange(index, steps[index]);
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                if (!dragging) {
                    // Tap: jump to the nearest tick.
                    int best = 0;
                    float bestDist = Float.MAX_VALUE;
                    for (int i = 0; i < steps.length; i++) {
                        final float d = Math.abs(tickX(i) - x);
                        if (d < bestDist) {
                            bestDist = d;
                            best = i;
                        }
                    }
                    if (best != index) {
                        index = best;
                        invalidate();
                        performHapticFeedback(
                                HapticFeedbackConstants.VIRTUAL_KEY);
                        if (listener != null) {
                            listener.onValueChange(index, steps[index]);
                        }
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
