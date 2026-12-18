package app.spektralab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * Material 3 segmented button (M3 spec: container + selected segment).
 *
 * <p>Used for the engine switch (2 segments), flash (3: 关/自动/开),
 * metering (3) and the zoom ratios (N: 0.6x/1x/5x). Flat Material 3:
 * a capsule container in surfaceContainer with a 1dp outlineVariant
 * stroke, the selected segment filled primaryContainer with bold
 * onPrimaryContainer text, unselected segments transparent with
 * onSurfaceVariant text. Dividers between segments are 1dp outlineVariant
 * lines, omitted adjacent to the selected segment (M3 rule).
 *
 * <p>No shadow layer, no gradients. All colours come from {@link M3Theme}.
 * The one exception is the Console 2001 skin: a metal plate container,
 * a carbon-black halftone selected segment and amber selected text
 * (see Console2001Drawable); every other skin keeps the flat fill.
 */
public class M3SegmentedView extends View {

    /** Fired only from user taps, never from {@link #setSelected}. */
    public interface OnSelectedListener {
        void onSelected(int index);
    }

    /** Fired when the user taps a disabled segment. The selection is
     *  left untouched; the caller explains why the segment is off. */
    public interface OnDisabledSelectedListener {
        void onDisabledSelected(int index);
    }

    private static final float HEIGHT_DP = 40f;
    private static final float TEXT_SP = 13f;
    private static final float STROKE_DP = 1f;
    private static final float TEXT_PAD_DP = 8f;
    private static final float TAP_SLOP_DP = 8f;
    /** A disabled segment's label alpha, matching View's 0.38 disabled alpha. */
    private static final int DISABLED_ALPHA = 97;

    private M3Theme theme;
    private String[] labels = new String[0];
    private int selected = -1;
    private OnSelectedListener listener;
    private OnDisabledSelectedListener disabledListener;
    /** Phase 6: per-segment disable (e.g. the sub-1x zoom ratios on a
     *  device whose HAL offers no zoom-ratio range). Same length as
     *  labels; null means nothing is disabled. A disabled segment
     *  stays visible (greyed) so the layout does not shift. */
    private boolean[] disabledSegments;
    /** Label size; 13sp default, the 30dp zoom strip uses 11sp. */
    private float textSizeSp = TEXT_SP;
    /** Retro focal style: separate metal buttons (7dp gaps, 8dp
     *  corners) with a ratio label + mm sub-label, used by the zoom
     *  switch on the retro-hardware presets only. */
    private boolean focalStyle;
    private String[] subLabels = new String[0];
    private int pressedSegment = -1;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dividerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    private float downX;
    private float downY;
    private boolean moved;

    public M3SegmentedView(Context context) {
        super(context);
        theme = M3Theme.load(context);
        setClickable(true);
        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(dp(STROKE_DP));
        dividerPaint.setStyle(Paint.Style.STROKE);
        dividerPaint.setStrokeWidth(dp(STROKE_DP));
        textPaint.setTextSize(sp(TEXT_SP));
        textPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setTheme(M3Theme t) {
        if (t == null) return;
        theme = t;
        invalidate();
    }

    /** Copy the labels, rebuild the segments, keep the selection clamped. */
    public void setLabels(String[] labels) {
        if (labels == null) labels = new String[0];
        // Sync paths re-set the same labels on every control change
        // (every focal-segment tap included); requestLayout there
        // relayouts the whole camera page mid lens-switch.
        if (java.util.Arrays.equals(this.labels, labels)) return;
        this.labels = new String[labels.length];
        System.arraycopy(labels, 0, this.labels, 0, labels.length);
        if (this.labels.length == 0) {
            selected = -1;
        } else if (selected < 0) {
            selected = 0;
        } else if (selected >= this.labels.length) {
            selected = this.labels.length - 1;
        }
        // Keep the disabled map the same length as the labels; a
        // re-label drops disable flags that no longer have a segment.
        if (disabledSegments != null
                && disabledSegments.length != this.labels.length) {
            final boolean[] kept = new boolean[this.labels.length];
            System.arraycopy(disabledSegments, 0, kept, 0,
                    Math.min(disabledSegments.length, kept.length));
            disabledSegments = kept;
        }
        requestLayout();
        invalidate();
    }

    /** Disable (grey out) individual segments. A disabled segment stays
     *  visible and tappable-for-explanation, but never becomes the
     *  selection. Pass null to clear all disables. */
    public void setDisabledSegments(boolean[] disabled) {
        if (disabled == null) {
            disabledSegments = null;
        } else {
            disabledSegments = new boolean[labels.length];
            System.arraycopy(disabled, 0, disabledSegments, 0,
                    Math.min(disabled.length, labels.length));
        }
        invalidate();
    }

    /** True when the segment at {@code index} is disabled. */
    public boolean isSegmentDisabled(int index) {
        return disabledSegments != null && index >= 0
                && index < disabledSegments.length && disabledSegments[index];
    }

    /** Select without firing the listener. */
    public void setSelected(int index) {
        if (labels.length == 0) {
            selected = -1;
            invalidate();
            return;
        }
        final int clamped = Math.max(0, Math.min(index, labels.length - 1));
        if (selected != clamped) {
            selected = clamped;
            invalidate();
        }
    }

    /** -1 when there are no labels. */
    public int getSelected() {
        return selected;
    }

    public void setOnSelectedListener(OnSelectedListener l) {
        listener = l;
    }

    public void setOnDisabledSelectedListener(OnDisabledSelectedListener l) {
        disabledListener = l;
    }

    /** The label size in sp (13 default). The tactile zoom strip sets
     *  11sp so its three labels fit the 30dp row. */
    public void setTextSizeSp(float sp) {
        textSizeSp = sp;
        textPaint.setTextSize(sp(sp));
        invalidate();
    }

    public void setFocalStyle(boolean focal, String[] subs) {
        final String[] next = subs == null ? new String[0] : subs.clone();
        if (focalStyle == focal
                && java.util.Arrays.equals(subLabels, next)) return;
        focalStyle = focal;
        subLabels = next;
        invalidate();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.38f);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        final int w = MeasureSpec.getSize(widthMeasureSpec);
        // Respect an exact height from the layout (the zoom switch is
        // laid out at 36dp to match its row; forcing 40dp here made it
        // stick out of the row). Otherwise fall back to the 40dp
        // Material 3 height every other segmented control uses.
        final int h = MeasureSpec.getMode(heightMeasureSpec)
                == MeasureSpec.EXACTLY
                ? MeasureSpec.getSize(heightMeasureSpec)
                : (int) dp(HEIGHT_DP);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final M3Theme t = theme;
        final int w = getWidth();
        final int h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (focalStyle && t instanceof TactileTheme
                && ((TactileTheme) t).console2001) {
            drawFocalButtons(canvas, w, h, (TactileTheme) t);
            return;
        }
        final float stroke = dp(STROKE_DP);
        final float radius = h / 2f;

        // Container: surfaceContainer capsule (Console 2001: a
        // raised metal plate with bevel edges).
        final boolean console = t instanceof TactileTheme
                && ((TactileTheme) t).console2001;
        final float density = getResources().getDisplayMetrics().density;
        final RectF outer = new RectF(0f, 0f, w, h);
        if (console) {
            Console2001Drawable.drawMetal(canvas, outer, radius, density,
                    Console2001Drawable.variantOf((TactileTheme) t));
        } else {
            fillPaint.setColor(t.surfaceContainer);
            canvas.drawRoundRect(outer, radius, radius, fillPaint);
        }

        // Selected segment: primaryContainer, rounded only on its outer
        // corners, inset by the stroke so the outline stays visible.
        if (selected >= 0 && selected < labels.length) {
            final float segW = (float) w / labels.length;
            final float left = selected * segW;
            final float right = left + segW;
            final float innerRadius = Math.max(0f, radius - stroke);
            final float[] radii = new float[8];
            if (selected == 0) {
                radii[0] = innerRadius;
                radii[1] = innerRadius;
                radii[6] = innerRadius;
                radii[7] = innerRadius;
            }
            if (selected == labels.length - 1) {
                radii[2] = innerRadius;
                radii[3] = innerRadius;
                radii[4] = innerRadius;
                radii[5] = innerRadius;
            }
            final Path p = new Path();
            p.addRoundRect(new RectF(
                    left + (selected == 0 ? stroke : 0f), stroke,
                    right - (selected == labels.length - 1 ? stroke : 0f),
                    h - stroke), radii, Path.Direction.CW);
            if (console) {
                // Carbon-black halftone selected segment; the amber
                // selected text below is the wayfinding light.
                Console2001Drawable.drawSelectedPath(canvas, p,
                        new RectF(left, 0f, right, h), density,
                        Console2001Drawable.variantOf((TactileTheme) t));
            } else {
                fillPaint.setColor(t.primaryContainer);
                canvas.drawPath(p, fillPaint);
            }

            // Pop celebration: a thick black border on the selected
            // segment plus two small star sparkles and a dot at its
            // top-right corner. Only when the skin sets panelPattern
            // (Pop); every other skin keeps the plain M3 fill.
            if (t instanceof TactileTheme
                    && ((TactileTheme) t).panelPattern) {
                strokePaint.setColor(0xFF111111);
                strokePaint.setStrokeWidth(dp(2.5f));
                canvas.drawPath(p, strokePaint);
                strokePaint.setStrokeWidth(dp(STROKE_DP));
                fillPaint.setColor(0xFF111111);
                final float sx = right - dp(14f);
                final float sy = dp(11f);
                canvas.drawPath(starPath(sx, sy, dp(5f)), fillPaint);
                canvas.drawPath(starPath(sx - dp(11f), sy + dp(7f),
                        dp(3f)), fillPaint);
                canvas.drawCircle(sx - dp(4f), sy + dp(12f), dp(1.5f),
                        fillPaint);
            }
        }

        // Dividers: 1dp outlineVariant between segments, skipped next to
        // the selected segment (M3 rule).
        if (labels.length > 1) {
            dividerPaint.setColor(t.outlineVariant);
            final float segW = (float) w / labels.length;
            for (int i = 1; i < labels.length; i++) {
                if (i == selected || i == selected + 1) continue;
                final float x = i * segW;
                canvas.drawLine(x, stroke, x, h - stroke, dividerPaint);
            }
        }

        // Outline stroke on top so divider ends stay clean. (The
        // Console metal plate already drew its own border.)
        if (!console) {
            strokePaint.setColor(t.outlineVariant);
            canvas.drawRoundRect(outer, radius, radius, strokePaint);
        }

        // Labels: 13sp, centred, single line, ellipsized to the segment.
        if (labels.length > 0) {
            final float segW = (float) w / labels.length;
            final float pad = dp(TEXT_PAD_DP);
            final float baseline =
                    h / 2f - (textPaint.ascent() + textPaint.descent()) / 2f;
            for (int i = 0; i < labels.length; i++) {
                final boolean isSel = i == selected;
                AppFonts.applyToPaint(getContext(), textPaint,
                        isSel ? android.graphics.Typeface.BOLD
                                : android.graphics.Typeface.NORMAL);
                textPaint.setColor(isSel ? t.onPrimaryContainer
                        : console ? t.onSurface : t.onSurfaceVariant);
                // Console selected text glows amber; clear the shadow
                // for every other label/skin so it never leaks.
                if (console && isSel) {
                    textPaint.setShadowLayer(dp(4f), 0f, 0f,
                            ((TactileTheme) t).retroWayfinding());
                } else {
                    textPaint.clearShadowLayer();
                }
                // A disabled segment reads as off, not as a choice.
                textPaint.setAlpha(isSegmentDisabled(i) ? DISABLED_ALPHA : 255);
                final String label = labels[i] == null ? "" : labels[i];
                final CharSequence shown = TextUtils.ellipsize(label,
                        textPaint, Math.max(0f, segW - 2f * pad),
                        TextUtils.TruncateAt.END);
                canvas.drawText(shown, 0, shown.length(),
                        i * segW + segW / 2f, baseline, textPaint);
            }
        }
    }

    /** Retro focal buttons: one metal button per segment, selected
     *  takes the selected fill; ratio over mm sub-label. */
    private void drawFocalButtons(Canvas canvas, int w, int h,
            TactileTheme t) {
        final int n = Math.max(1, labels.length);
        final float gap = dp(7f);
        final float segW = (w - gap * (n - 1)) / n;
        final float density = getResources().getDisplayMetrics().density;
        for (int i = 0; i < labels.length; i++) {
            final float left = i * (segW + gap);
            final float sink = i == pressedSegment ? dp(2f) : 0f;
            final RectF r = new RectF(left, sink, left + segW, h);
            if (i == selected) {
                Console2001Drawable.drawSelected(canvas, r, dp(8f),
                        density, Console2001Drawable.variantOf(t));
            } else {
                Console2001Drawable.drawMetal(canvas, r, dp(8f), density,
                        Console2001Drawable.variantOf(t));
            }
            final boolean isSel = i == selected;
            final int ink = isSel ? t.retroSelectedText()
                    : t.retroEngraved();
            textPaint.setColor(ink);
            textPaint.setAlpha(isSegmentDisabled(i) ? DISABLED_ALPHA : 255);
            if (isSel) {
                textPaint.setShadowLayer(dp(4f), 0f, 0f,
                        t.retroWayfinding());
            } else {
                textPaint.clearShadowLayer();
            }
            AppFonts.applyToPaint(getContext(), textPaint,
                    android.graphics.Typeface.BOLD);
            // Narrow windows: shrink the label to its segment
            // instead of letting it spill over the button edge.
            final String lab = labels[i] == null ? "" : labels[i];
            float labSize = sp(14.5f);
            textPaint.setTextSize(labSize);
            final float labW = textPaint.measureText(lab);
            final float labMax = Math.max(1f, segW - dp(8f));
            if (labW > labMax) {
                labSize *= labMax / labW;
                textPaint.setTextSize(labSize);
            }
            final float cx = left + segW / 2f;
            canvas.drawText(lab, cx,
                    sink + h / 2f - dp(1f), textPaint);
            if (i < subLabels.length && subLabels[i] != null) {
                float subSize = sp(8.5f);
                textPaint.setTextSize(subSize);
                final float subW =
                        textPaint.measureText(subLabels[i]);
                if (subW > labMax) {
                    subSize *= labMax / subW;
                    textPaint.setTextSize(subSize);
                }
                textPaint.setAlpha(isSegmentDisabled(i)
                        ? DISABLED_ALPHA : 191);
                canvas.drawText(subLabels[i], cx,
                        sink + h / 2f + dp(12f), textPaint);
            }
            textPaint.setAlpha(255);
        }
        textPaint.clearShadowLayer();
        textPaint.setTextSize(sp(textSizeSp));
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled() || labels.length == 0) return false;
        final float slop = dp(TAP_SLOP_DP);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                moved = false;
                pressedSegment = segmentAt(event.getX());
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(event.getX() - downX) > slop
                        || Math.abs(event.getY() - downY) > slop) {
                    moved = true;
                }
                return true;
            case MotionEvent.ACTION_UP:
                pressedSegment = -1;
                invalidate();
                if (!moved) {
                    final int clamped = segmentAt(event.getX());
                    if (isSegmentDisabled(clamped)) {
                        // Disabled, not dead: explain, do not select.
                        performHapticFeedback(
                                HapticFeedbackConstants.VIRTUAL_KEY);
                        if (disabledListener != null) {
                            disabledListener.onDisabledSelected(clamped);
                        }
                        performClick();
                        return true;
                    }
                    if (clamped != selected) {
                        selected = clamped;
                        invalidate();
                    }
                    performHapticFeedback(
                            HapticFeedbackConstants.VIRTUAL_KEY);
                    if (listener != null) listener.onSelected(clamped);
                    performClick();
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                moved = false;
                pressedSegment = -1;
                invalidate();
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    /** Segment index for an x position, honouring the focal-style
     *  gaps (a tap in a gap picks the nearer button). */
    private int segmentAt(float x) {
        if (labels.length == 0 || getWidth() <= 0) return 0;
        if (focalStyle && theme instanceof TactileTheme
                && ((TactileTheme) theme).console2001) {
            final float gap = dp(7f);
            final float segW = (getWidth() - gap * (labels.length - 1))
                    / labels.length;
            final int i = (int) ((x + gap / 2f) / (segW + gap));
            return Math.max(0, Math.min(i, labels.length - 1));
        }
        final int index = (int) (x / getWidth() * labels.length);
        return Math.max(0, Math.min(index, labels.length - 1));
    }

    /** A 4-point star (sparkle) path centred at (cx, cy) with outer
     *  radius r -- the Pop selected-segment flourish. */
    private static Path starPath(float cx, float cy, float r) {
        final float inner = r * 0.32f;
        final Path p = new Path();
        for (int i = 0; i < 8; i++) {
            final double a = Math.PI / 4 * i - Math.PI / 2;
            final float rr = (i % 2 == 0) ? r : inner;
            final float x = cx + (float) (Math.cos(a) * rr);
            final float y = cy + (float) (Math.sin(a) * rr);
            if (i == 0) p.moveTo(x, y);
            else p.lineTo(x, y);
        }
        p.close();
        return p;
    }

    private float dp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v,
                getResources().getDisplayMetrics());
    }
}
