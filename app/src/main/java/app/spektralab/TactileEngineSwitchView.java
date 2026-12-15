package app.spektralab;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * Phase 4: the top bar's engine switch -- the prototype's two-way
 * slider (max 196x36dp, 18dp radius, SpektraLab | Fotufilm) with a
 * sliding active thumb. Tap either half to switch; the thumb glides
 * (200 ms) and a switch vibrates once. Labels use the main text colour
 * (the prototype's choice, even where the thumb is pale yellow on the
 * Forest skin). No shadow layer: the thumb's shadow is a translucent
 * rounded rect behind it. Console 2001: metal track, carbon-black
 * halftone thumb, amber label on the selected engine, engraved
 * indigo on the other.
 */
public class TactileEngineSwitchView extends View {

    /** Fired only from user taps, never from {@link #setEngine}. */
    public interface OnEngineChangeListener {
        void onEngineChange(int engine);
    }

    private static final float MAX_WIDTH_DP = 196f;
    private static final float HEIGHT_DP = 36f;
    private static final float PAD_DP = 3f;
    private static final float TEXT_SP = 11.5f;
    private static final long ANIM_MS = 200L;

    private TactileTheme theme;
    private int engine = FilmRollStore.ENGINE_SPEKTRALAB;
    private OnEngineChangeListener listener;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();

    /** The thumb's position: 0 = SpektraLab, 1 = Fotufilm. */
    private float thumbOffset;
    private ValueAnimator thumbAnimator;

    public TactileEngineSwitchView(Context context) {
        super(context);
        theme = TactileTheme.load(context);
        setClickable(true);
        textPaint.setTextSize(sp(TEXT_SP));
        AppFonts.applyToPaint(getContext(), textPaint, android.graphics.Typeface.BOLD);
        textPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setTheme(TactileTheme t) {
        if (t == null) return;
        theme = t;
        invalidate();
    }

    /** Set without firing the listener. */
    public void setEngine(int engine) {
        this.engine = engine;
        animateThumbTo(engine == FilmRollStore.ENGINE_FOTUFILM ? 1f : 0f);
    }

    public int getEngine() {
        return engine;
    }

    public void setOnEngineChangeListener(OnEngineChangeListener l) {
        listener = l;
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.38f);
    }

    private void animateThumbTo(float target) {
        if (thumbAnimator != null) thumbAnimator.cancel();
        thumbAnimator = ValueAnimator.ofFloat(thumbOffset, target);
        thumbAnimator.setDuration(ANIM_MS);
        thumbAnimator.addUpdateListener(a -> {
            thumbOffset = (float) a.getAnimatedValue();
            invalidate();
        });
        thumbAnimator.start();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        final int maxW = (int) dp(MAX_WIDTH_DP);
        final int w = resolveSize(maxW, widthMeasureSpec);
        setMeasuredDimension(Math.min(w, maxW),
                resolveSize((int) dp(HEIGHT_DP), heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final TactileTheme t = theme;
        final float w = getWidth();
        final float h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (t.console2001) {
            drawRetroButtons(canvas, w, h);
            return;
        }
        final float radius = h / 2f;
        final float density = getResources().getDisplayMetrics().density;
        // Track: panel fill, darker top edge, lighter bottom edge
        // (Console 2001: raised metal plate).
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
        // Thumb: a soft dark rounded rect behind it, then the active
        // fill. Width is half the track minus the padding, per the
        // prototype (calc(50% - 3px)).
        final float thumbW = (w - dp(2 * PAD_DP)) / 2f;
        final float thumbH = h - dp(2 * PAD_DP);
        final float thumbLeft = dp(PAD_DP) + thumbOffset * thumbW;
        final float thumbRadius = thumbH / 2f;
        tmpRect.set(thumbLeft, dp(PAD_DP) + dp(1.5f),
                thumbLeft + thumbW, dp(PAD_DP) + thumbH + dp(1.5f));
        shadowPaint.setColor(t.shadowDark);
        canvas.drawRoundRect(tmpRect, thumbRadius, thumbRadius, shadowPaint);
        tmpRect.set(thumbLeft, dp(PAD_DP),
                thumbLeft + thumbW, dp(PAD_DP) + thumbH);
        if (t.console2001) {
            Console2001Drawable.drawSelected(canvas, tmpRect, thumbRadius,
                    density, Console2001Drawable.variantOf(t));
        } else {
            thumbPaint.setColor(t.panelActive);
            canvas.drawRoundRect(tmpRect, thumbRadius, thumbRadius,
                    thumbPaint);
        }
        // Labels, centred on each half. Console 2001: amber on the
        // selected engine (wayfinding), engraved indigo on the other.
        final Paint.FontMetrics fm = textPaint.getFontMetrics();
        final float ty = h / 2f - (fm.ascent + fm.descent) / 2f;
        final boolean fotu = engine == FilmRollStore.ENGINE_FOTUFILM;
        textPaint.setColor(t.console2001 && !fotu
                ? t.retroWayfinding() : t.onSurface);
        if (t.console2001 && !fotu) {
            textPaint.setShadowLayer(dp(4f), 0f, 0f,
                    t.retroWayfinding());
        } else {
            textPaint.clearShadowLayer();
        }
        canvas.drawText("SpektraLab", w / 4f, ty, textPaint);
        textPaint.setColor(t.console2001 && fotu
                ? t.retroWayfinding() : t.onSurface);
        if (t.console2001 && fotu) {
            textPaint.setShadowLayer(dp(4f), 0f, 0f,
                    t.retroWayfinding());
        } else {
            textPaint.clearShadowLayer();
        }
        canvas.drawText("Fotufilm", w * 3f / 4f, ty, textPaint);
        textPaint.clearShadowLayer();
    }

    /** Retro-hardware engine switch: two joined metal buttons
     *  (8dp outer corners, square seam), selected half takes the
     *  selected fill with SPEKTRA / FOTUFILM labels. The thumb
     *  offset still animates the seam position. */
    private void drawRetroButtons(Canvas canvas, float w, float h) {
        final TactileTheme t = theme;
        final float density = getResources().getDisplayMetrics().density;
        final float sink = isPressed() ? dp(2f) : 0f;
        canvas.save();
        canvas.translate(0f, sink);
        final float bh = h - sink;
        tmpRect.set(0, 0, w, bh);
        Console2001Drawable.drawMetal(canvas, tmpRect, dp(8f), density,
                Console2001Drawable.variantOf(t));
        // Selected half, clipped to the joined-button outline.
        final float half = w / 2f;
        final float selLeft = thumbOffset * half;
        canvas.save();
        final android.graphics.Path clip = new android.graphics.Path();
        clip.addRoundRect(new android.graphics.RectF(0, 0, w, bh),
                dp(8f), dp(8f), android.graphics.Path.Direction.CW);
        canvas.clipPath(clip);
        tmpRect.set(selLeft, 0, selLeft + half, bh);
        Console2001Drawable.drawSelected(canvas, tmpRect, 0f, density,
                Console2001Drawable.variantOf(t));
        canvas.restore();
        // Seam line.
        edgePaint.setColor(t.creamConsole ? 0xFFB08D57 : 0xFF5D6FB4);
        edgePaint.setStrokeWidth(Math.max(1f, dp(1f)));
        canvas.drawLine(half, dp(2f), half, bh - dp(2f), edgePaint);
        final boolean fotu = engine == FilmRollStore.ENGINE_FOTUFILM;
        final Paint.FontMetrics fm = textPaint.getFontMetrics();
        final float ty = bh / 2f - (fm.ascent + fm.descent) / 2f;
        textPaint.setTextSize(sp(12f));
        textPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        textPaint.setColor(!fotu ? t.retroSelectedText()
                : t.retroEngraved());
        if (!fotu) {
            textPaint.setShadowLayer(dp(4f), 0f, 0f,
                    t.retroWayfinding());
        } else {
            textPaint.clearShadowLayer();
        }
        canvas.drawText("SPEKTRA", w / 4f, ty, textPaint);
        textPaint.setColor(fotu ? t.retroSelectedText()
                : t.retroEngraved());
        if (fotu) {
            textPaint.setShadowLayer(dp(4f), 0f, 0f,
                    t.retroWayfinding());
        } else {
            textPaint.clearShadowLayer();
        }
        canvas.drawText("FOTUFILM", w * 3f / 4f, ty, textPaint);
        textPaint.clearShadowLayer();
        canvas.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            setPressed(true);
            invalidate();
            return true;
        }
        if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            setPressed(false);
            invalidate();
            return true;
        }
        if (e.getActionMasked() != MotionEvent.ACTION_UP) return false;
        setPressed(false);
        invalidate();
        final int next = e.getX() < getWidth() / 2f
                ? FilmRollStore.ENGINE_SPEKTRALAB
                : FilmRollStore.ENGINE_FOTUFILM;
        if (next != engine) {
            engine = next;
            animateThumbTo(next == FilmRollStore.ENGINE_FOTUFILM ? 1f : 0f);
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            if (listener != null) listener.onEngineChange(next);
        }
        return true;
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private float sp(float v) {
        return v * getResources().getDisplayMetrics().scaledDensity;
    }
}
