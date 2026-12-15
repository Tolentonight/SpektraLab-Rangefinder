package app.spektralab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * The manual-focus slider -- the mechanical tick wheel for MF mode.
 *
 * <p>Same tactile language as the EV dial (36dp tall, 11dp radius,
 * inset track, edge lines that end where the corner curve begins),
 * but for focus distance: 9 detents spaced evenly in diopters
 * (1/distance), from nearest at the left to infinity at the right.
 * The left end carries a small drawn flower (macro), the right end an
 * infinity mark; the ends and the centre tick are taller and in the
 * accent colour, and a 14dp active indicator glides across the track
 * to the current detent.
 *
 * <p>Drag 14dp per detent with snap and a light vibration per detent;
 * a tap jumps to the nearest detent. Disabled dims the slider and
 * ignores input (same as the EV dial). Console 2001: carbon knurled
 * wheel track, pale ticks/marks, amber index triangle.
 */
public class MfSliderView extends View {

    /** Fired only from user drags/taps, never from {@link #setDiopters}. */
    public interface OnValueChangeListener {
        void onValueChange(int index, float diopters);
    }

    private static final float HEIGHT_DP = 36f;
    private static final float RADIUS_DP = 11f;
    private static final float PAD_DP = 10f;
    /** Room reserved at each end for the flower / infinity mark. */
    private static final float END_DP = 20f;
    private static final float TICK_DP = 14f;
    private static final float MINOR_TICK_DP = 12f;
    private static final float MAJOR_TICK_DP = 20f;
    private static final float INDICATOR_DP = 14f;
    private static final float TAP_SLOP_DP = 8f;

    private TactileTheme theme;
    /** The lens's minimum focus distance in diopters (0 = unknown /
     *  fixed-focus). The detents span [minFocus .. 0]. */
    private float minFocus = 0f;
    /** Detent index: 0 = nearest, last = infinity. */
    private int index = CameraSettings.FOCUS_DETENTS - 1;
    private OnValueChangeListener listener;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint indicatorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();

    private float downX;
    private int downIndex;
    private boolean dragging;

    public MfSliderView(Context context) {
        super(context);
        theme = TactileTheme.load(context);
        setClickable(true);
    }

    public void setTheme(TactileTheme t) {
        if (t == null) return;
        theme = t;
        invalidate();
    }

    /** The lens's minimum focus distance in diopters; the detents are
     *  re-spaced to it. The index is clamped to the detent range. */
    public void setMinFocus(float minFocus) {
        final float next = Math.max(0f, minFocus);
        if (this.minFocus != next) {
            this.minFocus = next;
            invalidate();
        }
    }

    public float getMinFocus() {
        return minFocus;
    }

    /** Set by diopters (nearest detent), without firing the listener. */
    public void setDiopters(float diopters) {
        setIndex(CameraSettings.focusIndexForDiopters(diopters, minFocus));
    }

    /** Set without firing the listener. */
    public void setIndex(int index) {
        final int clamped = Math.max(0, Math.min(
                CameraSettings.FOCUS_DETENTS - 1, index));
        if (this.index != clamped) {
            this.index = clamped;
            invalidate();
        }
    }

    public int getIndex() {
        return index;
    }

    /** The current focus distance in diopters (0 = infinity). */
    public float getDiopters() {
        return CameraSettings.focusDioptersForIndex(index, minFocus);
    }

    public void setOnValueChangeListener(OnValueChangeListener l) {
        listener = l;
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.38f);
    }

    /** The x of a detent's centre. */
    private float tickX(int i) {
        final float w = getWidth();
        final float pad = dp(PAD_DP);
        final float end = dp(END_DP);
        final int last = CameraSettings.FOCUS_DETENTS - 1;
        if (last <= 0) return w / 2f;
        return pad + end + (w - 2 * pad - 2 * end) * i / last;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(resolveSize((int) dp(120), widthMeasureSpec),
                resolveSize((int) dp(HEIGHT_DP), heightMeasureSpec));
    }

    /** A small five-petal flower (macro mark), drawn with plain
     *  circles -- no font dependency, so it renders on any device. */
    private void drawFlower(Canvas canvas, float cx, float cy) {
        final float petalR = dp(2f);
        final float ringR = dp(3.5f);
        markPaint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 5; i++) {
            final double a = Math.PI * 2 * i / 5 - Math.PI / 2;
            canvas.drawCircle(cx + (float) (Math.cos(a) * ringR),
                    cy + (float) (Math.sin(a) * ringR), petalR, markPaint);
        }
        canvas.drawCircle(cx, cy, dp(1.5f), markPaint);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final TactileTheme t = theme;
        final float w = getWidth();
        final float h = getHeight();
        if (w <= 0 || h <= 0) return;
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
        // End marks: flower (macro) left, infinity right. The
        // infinity glyph is drawn in the system font, which always
        // carries U+221E; Newsreader's coverage of it is not assumed.
        final float cy = h / 2f;
        markPaint.setColor(t.console2001 ? 0xCCD5DDF9
                : TactileTheme.alpha(t.onSurfaceVariant, 0.8f));
        drawFlower(canvas, dp(PAD_DP) + dp(END_DP) / 2f, cy);
        markPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        markPaint.setTextSize(dp(14));
        markPaint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText("∞", w - dp(PAD_DP) - dp(END_DP) / 2f,
                cy + dp(14) * 0.35f, markPaint);
        markPaint.setTextAlign(Paint.Align.LEFT);
        // Ticks: ends and centre are major (taller, accent).
        tickPaint.setStrokeWidth(dp(2));
        tickPaint.setStrokeCap(Paint.Cap.ROUND);
        final int last = CameraSettings.FOCUS_DETENTS - 1;
        for (int i = 0; i <= last; i++) {
            final boolean major = i == 0 || i == last || i == last / 2;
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
        // Indicator: 14dp wide, active fill, over the current detent.
        final float cx = tickX(index);
        final float half = dp(INDICATOR_DP) / 2f;
        final float top = dp(3);
        final float bottom = h - dp(3);
        tmpRect.set(Math.max(dp(3), cx - half), top,
                Math.min(w - dp(3), cx + half), bottom);
        if (t.console2001) {
            // Amber index triangle over the current detent.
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
                final int next = Math.max(0, Math.min(
                        CameraSettings.FOCUS_DETENTS - 1,
                        downIndex + stepsMoved));
                if (next != index) {
                    index = next;
                    invalidate();
                    performHapticFeedback(
                            HapticFeedbackConstants.VIRTUAL_KEY);
                    if (listener != null) {
                        listener.onValueChange(index, getDiopters());
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                if (!dragging) {
                    // Tap: jump to the nearest detent.
                    int best = 0;
                    float bestDist = Float.MAX_VALUE;
                    final int last = CameraSettings.FOCUS_DETENTS - 1;
                    for (int i = 0; i <= last; i++) {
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
                            listener.onValueChange(index, getDiopters());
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
