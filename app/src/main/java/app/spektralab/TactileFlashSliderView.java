package app.spektralab;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * Phase 4: the top bar's flash switch -- the prototype's mechanical
 * slider (78x36dp, 30dp knob, lightning bolt, off -> auto -> on).
 *
 * <p>Layout (prototype): the knob travels 0 / 21 / 42dp inside a 3dp
 * inset track. Off: the knob is the chassis colour; auto: the knob is
 * the skin's active colour; on: the knob is #F5B942 with a dark bolt.
 * Tap cycles off -> auto -> on; dragging the knob snaps to the nearest
 * detent on release. The knob animates (180 ms) and a state change
 * vibrates once. No text, no shadow layer: the inset is a darker top
 * edge and a lighter bottom edge, the knob's shadow is a translucent
 * circle behind it. Console 2001: metal track; off is a metal knob
 * with an engraved bolt, auto/on are carbon knobs (pale bolt on
 * auto, amber bolt on on -- amber only signals the live state).
 */
public class TactileFlashSliderView extends View {

    /** Fired only from user taps/drags, never from {@link #setState}. */
    public interface OnFlashChangeListener {
        void onFlashChange(int flash);
    }

    private static final float WIDTH_DP = 78f;
    private static final float HEIGHT_DP = 36f;
    /** 26dp knob inside the 36dp track: 5dp of air above and below,
     *  so the knob can never read as bulging out of the pill. The
     *  30dp knob from the first build looked oversized on device. */
    private static final float KNOB_DP = 26f;
    private static final float PAD_DP = 3f;
    private static final float TRAVEL_DP = WIDTH_DP - 2 * PAD_DP - KNOB_DP;
    private static final float BOLT_DP = 15f;
    private static final long ANIM_MS = 180L;

    private TactileTheme theme;
    private int flash = CameraSettings.FLASH_OFF;
    private OnFlashChangeListener listener;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boltPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();
    private final Path boltPath = new Path();

    /** The knob's current offset in px (0 .. travel). */
    private float knobOffset;
    private ValueAnimator knobAnimator;
    private float downX;
    private float downOffset;
    private boolean dragging;

    public TactileFlashSliderView(Context context) {
        super(context);
        theme = TactileTheme.load(context);
        setClickable(true);
        boltPaint.setStyle(Paint.Style.FILL);
        // The knob's shadow is a soft translucent disc, not a solid
        // one: the first build never set an alpha here, so the
        // "shadow" was a fully opaque dark disc that read as a dirty
        // smudge peeking out from under the knob.
        shadowPaint.setAlpha(70);
        // The prototype's lightning bolt, as one smooth filled shape:
        // the Material Symbols rounded bolt (24x24), translated to
        // moveTo/lineTo/cubicTo. The old sharp zigzag polygon had a
        // concave bite in the middle that aliased into a visible
        // notch at 15dp and read as two shapes pieced together.
        boltPath.moveTo(11, 21);
        boltPath.lineTo(10, 21);
        boltPath.lineTo(11, 14);
        boltPath.lineTo(7.5f, 14);
        boltPath.cubicTo(6.92f, 14, 6.93f, 13.68f, 7.12f, 13.34f);
        boltPath.lineTo(7.19f, 13.22f);
        boltPath.cubicTo(8.48f, 10.94f, 10.42f, 7.54f, 13, 3);
        boltPath.lineTo(14, 3);
        boltPath.lineTo(13, 10);
        boltPath.lineTo(16.5f, 10);
        boltPath.cubicTo(16.99f, 10, 17.06f, 10.33f, 16.97f, 10.51f);
        boltPath.lineTo(16.9f, 10.66f);
        boltPath.cubicTo(14.96f, 15.38f, 12.85f, 18.9f, 11, 21);
        boltPath.close();
    }

    public void setTheme(TactileTheme t) {
        if (t == null) return;
        theme = t;
        invalidate();
    }

    /** Set without firing the listener. */
    public void setState(int flash) {
        this.flash = flash;
        animateKnobTo(detentOffset(flash));
    }

    public int getState() {
        return flash;
    }

    public void setOnFlashChangeListener(OnFlashChangeListener l) {
        listener = l;
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.38f);
    }

    private float detentOffset(int state) {
        switch (state) {
            case CameraSettings.FLASH_AUTO: return dp(TRAVEL_DP / 2f);
            case CameraSettings.FLASH_ON: return dp(TRAVEL_DP);
            default: return 0f;
        }
    }

    private int stateForOffset(float offset) {
        final float travel = dp(TRAVEL_DP);
        if (offset < travel / 4f) return CameraSettings.FLASH_OFF;
        if (offset < travel * 3f / 4f) return CameraSettings.FLASH_AUTO;
        return CameraSettings.FLASH_ON;
    }

    private void animateKnobTo(float target) {
        if (knobAnimator != null) knobAnimator.cancel();
        knobAnimator = ValueAnimator.ofFloat(knobOffset, target);
        knobAnimator.setDuration(ANIM_MS);
        knobAnimator.addUpdateListener(a -> {
            knobOffset = (float) a.getAnimatedValue();
            invalidate();
        });
        knobAnimator.start();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(resolveSize((int) dp(WIDTH_DP), widthMeasureSpec),
                resolveSize((int) dp(HEIGHT_DP), heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final TactileTheme t = theme;
        final float w = getWidth();
        final float h = getHeight();
        if (w <= 0 || h <= 0) return;
        // Hard clip: nothing in this view may draw outside its own
        // bounds, whatever the knob animation or shadow does.
        canvas.save();
        canvas.clipRect(0, 0, w, h);
        if (t.console2001) {
            drawRetroButton(canvas, w, h);
            canvas.restore();
            return;
        }
        final float radius = h / 2f;
        final float density = getResources().getDisplayMetrics().density;
        // Track: panel fill with a darker top edge (inset) and a lighter
        // bottom edge, per the prototype's inset shadow (Console
        // 2001: raised metal plate).
        tmpRect.set(0, 0, w, h);
        if (t.console2001) {
            Console2001Drawable.drawMetal(canvas, tmpRect, radius,
                    density, Console2001Drawable.variantOf(t));
        } else {
            trackPaint.setColor(t.surfaceContainer);
            canvas.drawRoundRect(tmpRect, radius, radius, trackPaint);
        }
        edgePaint.setColor(t.console2001 ? 0x00000000 : t.shadowDark);
        edgePaint.setStrokeWidth(Math.max(1f, dp(1.5f)));
        // The edge lines must end where the pill's corner curve
        // begins (x = radius): the old 6dp inset let the line ends
        // float outside the rounded corners, past the curve.
        canvas.drawLine(radius, dp(1.5f), w - radius, dp(1.5f), edgePaint);
        edgePaint.setColor(t.console2001 ? 0x00000000 : t.shadowLight);
        canvas.drawLine(radius, h - dp(1.5f), w - radius, h - dp(1.5f),
                edgePaint);
        // Knob: a soft dark circle behind it, then the knob itself,
        // then a thin ring so the knob's edge stays crisp against
        // the track (in the off state the knob is the chassis colour
        // and otherwise merges with the background outside the pill).
        final float knobR = dp(KNOB_DP) / 2f;
        final float knobCx = dp(PAD_DP) + knobR + knobOffset;
        final float knobCy = h / 2f;
        shadowPaint.setColor(t.shadowDark);
        // setColor resets the alpha to the color's own (opaque),
        // so the translucency has to be set after it, every draw.
        shadowPaint.setAlpha(70);
        canvas.drawCircle(knobCx, knobCy + dp(1f), knobR, shadowPaint);
        if (t.console2001 && flash != CameraSettings.FLASH_OFF) {
            // Carbon knob for auto/on (selected-state language).
            tmpRect.set(knobCx - knobR, knobCy - knobR,
                    knobCx + knobR, knobCy + knobR);
            Console2001Drawable.drawSelected(canvas, tmpRect, knobR,
                    density, Console2001Drawable.variantOf(t));
        } else {
            switch (flash) {
                case CameraSettings.FLASH_AUTO:
                    knobPaint.setColor(t.panelActive);
                    break;
                case CameraSettings.FLASH_ON:
                    knobPaint.setColor(t.flashOn);
                    break;
                default:
                    knobPaint.setColor(t.console2001
                            ? 0xFFC9D3F6 : t.surface);
                    break;
            }
            canvas.drawCircle(knobCx, knobCy, knobR, knobPaint);
        }
        edgePaint.setStyle(Paint.Style.STROKE);
        edgePaint.setStrokeWidth(Math.max(1f, dp(1)));
        edgePaint.setColor(t.onSurface);
        edgePaint.setAlpha(90);
        canvas.drawCircle(knobCx, knobCy, knobR - dp(0.5f), edgePaint);
        edgePaint.setAlpha(255);
        edgePaint.setStyle(Paint.Style.FILL);
        // Lightning bolt, centred on the knob. Console 2001: amber
        // only on ON, pale on the carbon auto knob, engraved on off.
        if (t.console2001) {
            boltPaint.setColor(flash == CameraSettings.FLASH_ON
                    ? t.retroWayfinding()
                    : flash == CameraSettings.FLASH_AUTO
                            ? t.retroPale()
                            : t.retroEngraved());
        } else if (flash == CameraSettings.FLASH_ON) {
            boltPaint.setColor(0xFF1C1917);
        } else {
            boltPaint.setColor(t.onSurface);
        }
        final float scale = dp(BOLT_DP) / 24f;
        canvas.save();
        canvas.translate(knobCx - dp(BOLT_DP) / 2f,
                knobCy - dp(BOLT_DP) / 2f);
        canvas.scale(scale, scale);
        canvas.drawPath(boltPath, boltPaint);
        canvas.restore();
        canvas.restore();
    }

    /** Retro-hardware flash button (both retro presets): metal
     *  button, bolt + OFF/AUTO/ON text; ON takes the selected fill
     *  (carbon / orange), AUTO stays metal with wayfinding ink,
     *  OFF is engraved. Press sinks 2dp. Tap/drag logic unchanged. */
    private void drawRetroButton(Canvas canvas, float w, float h) {
        final TactileTheme t = theme;
        final float density = getResources().getDisplayMetrics().density;
        final float sink = isPressed() ? dp(2f) : 0f;
        canvas.save();
        canvas.translate(0f, sink);
        tmpRect.set(0, 0, w, h - sink);
        if (flash == CameraSettings.FLASH_ON) {
            Console2001Drawable.drawSelected(canvas, tmpRect, dp(8f),
                    density, Console2001Drawable.variantOf(t));
        } else {
            Console2001Drawable.drawMetal(canvas, tmpRect, dp(8f),
                    density, Console2001Drawable.variantOf(t));
        }
        final String label = flash == CameraSettings.FLASH_ON ? "ON"
                : flash == CameraSettings.FLASH_AUTO ? "AUTO" : "OFF";
        final int ink = flash == CameraSettings.FLASH_ON
                ? t.retroSelectedText()
                : flash == CameraSettings.FLASH_AUTO
                        ? t.retroWayfinding() : t.retroEngraved();
        boltPaint.setTextSize(dp(11f));
        boltPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        final float textW = boltPaint.measureText(label);
        final float bolt = dp(13f);
        final float total = bolt + dp(4f) + textW;
        final float x0 = (w - total) / 2f;
        final float cy = (h - sink) / 2f;
        boltPaint.setColor(ink);
        if (flash == CameraSettings.FLASH_ON) {
            boltPaint.setShadowLayer(dp(4f), 0f, 0f,
                    t.retroWayfinding());
        }
        canvas.save();
        canvas.translate(x0, cy - bolt / 2f);
        canvas.scale(bolt / 24f, bolt / 24f);
        canvas.drawPath(boltPath, boltPaint);
        canvas.restore();
        boltPaint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(label, x0 + bolt + dp(4f),
                cy + dp(11f) * 0.35f, boltPaint);
        boltPaint.clearShadowLayer();
        canvas.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        final float x = e.getX();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                setPressed(true);
                invalidate();
                downX = x;
                downOffset = knobOffset;
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(x - downX) > dp(8)) dragging = true;
                if (dragging) {
                    final float travel = dp(TRAVEL_DP);
                    knobOffset = Math.max(0f, Math.min(travel,
                            downOffset + (x - downX)));
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP: {
                setPressed(false);
                if (!dragging) {
                    // Tap: cycle off -> auto -> on.
                    final int next = flash == CameraSettings.FLASH_OFF
                            ? CameraSettings.FLASH_AUTO
                            : flash == CameraSettings.FLASH_AUTO
                                    ? CameraSettings.FLASH_ON
                                    : CameraSettings.FLASH_OFF;
                    flash = next;
                    animateKnobTo(detentOffset(next));
                    performHapticFeedback(
                            HapticFeedbackConstants.VIRTUAL_KEY);
                    if (listener != null) listener.onFlashChange(next);
                } else {
                    final int snapped = stateForOffset(knobOffset);
                    if (snapped != flash) {
                        flash = snapped;
                        performHapticFeedback(
                                HapticFeedbackConstants.VIRTUAL_KEY);
                        if (listener != null) {
                            listener.onFlashChange(snapped);
                        }
                    }
                    animateKnobTo(detentOffset(snapped));
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                setPressed(false);
                invalidate();
                animateKnobTo(detentOffset(flash));
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
