package app.spektralab;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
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
 * Haze dark). Console 2001: a knurled ring around a metal dome, with
 * an amber inner ring and centre dot (wayfinding only); the press
 * sink/scale is unchanged, and a user shutter pattern still draws
 * faintly on the dome.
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
    /** The pattern drawn on the core disc (one of
     *  TactileTheme.SHUTTER_PATTERNS). setTheme() resolves it from
     *  the skin default + the user's override, so the view is
     *  always in sync after a re-theme. */
    private String pattern = TactileTheme.SHUTTER_PATTERN_SOLID;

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
        pattern = TactileTheme.effectiveShutterPattern(getContext(), t);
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
        final float outerR = t.console2001
                ? Math.min(getWidth(), getHeight()) / 2f - dp(1f)
                : dp(SIZE_DP) / 2f;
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
        if (t.console2001) {
            drawConsoleKey(canvas, cx, cy, outerR);
            canvas.restore();
            return;
        }
        // Outer ring: 3dp shutter-ring stroke.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(RING_DP));
        paint.setColor(t.shutterRing);
        canvas.drawCircle(cx, cy, outerR - dp(RING_DP) / 2f, paint);
        // Core disc, scaled while pressed.
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(t.shutterCore);
        final float discR = (outerR - dp(RING_DP)) * discScale;
        canvas.drawCircle(cx, cy, discR, paint);
        // Pattern on the core disc, clipped to the disc so nothing
        // escapes the circle (the disc is round; the pattern is
        // drawn inside its radius, which also tracks the press
        // scale). The pattern colour is the inverse of the core --
        // light on a dark core, dark on a light core -- at a faint
        // alpha, so the key still reads as a button.
        if (!TactileTheme.SHUTTER_PATTERN_SOLID.equals(pattern)) {
            final int patternColor = TactileTheme.isDarkColor(t.shutterCore)
                    ? 0x4DFFFFFF : 0x40000000;
            canvas.save();
            final Path clip = new Path();
            clip.addCircle(cx, cy, discR, Path.Direction.CW);
            canvas.clipPath(clip);
            drawShutterPattern(canvas, cx, cy, discR, patternColor);
            canvas.restore();
        }
        // Inner micro-ring: 1dp white at 16% alpha, inset 6dp.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, dp(1)));
        paint.setColor(0x29FFFFFF);
        canvas.drawCircle(cx, cy,
                (outerR - dp(MICRO_INSET_DP)) * discScale, paint);
        canvas.restore();
    }

    /** Console 2001 key: knurled outer ring (alternating light/dark
     *  wedges), metal dome with a radial highlight, amber inner ring
     *  and centre dot. The dome tracks the press scale; the ring
     *  stays put, like a real key in its collar. */
    private void drawConsoleKey(Canvas canvas, float cx, float cy,
            float outerR) {
        // Knurled ring: 45 wedges, 4 degrees light / 4 degrees dark.
        paint.setStyle(Paint.Style.FILL);
        final RectF ringRect = new RectF(cx - outerR, cy - outerR,
                cx + outerR, cy + outerR);
        final boolean cream = theme.creamConsole;
        for (int i = 0; i < 45; i++) {
            paint.setColor(cream
                    ? (i % 2 == 0 ? 0xFFC9A86A : 0xFF7A5A30)
                    : (i % 2 == 0 ? 0xFF6B7490 : 0xFF2C3140));
            canvas.drawArc(ringRect, i * 8f, 8f, true, paint);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, dp(1f)));
        paint.setColor(cream ? 0xFF8A6A38 : 0xFF454E63);
        canvas.drawCircle(cx, cy, outerR - dp(0.5f), paint);
        // Metal dome, scaled while pressed.
        final float domeR = (outerR - dp(7f)) * discScale;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new RadialGradient(cx - domeR * 0.35f,
                cy - domeR * 0.4f, domeR * 1.5f,
                cream ? new int[]{0xFFFFFAF0, 0xFFF7ECD4, 0xFFECD9B4,
                        0xFFD9BA84}
                      : new int[]{0xFFF2F5FF, 0xFFB9C6F0, 0xFF8498D6,
                        0xFF6478BA},
                new float[]{0f, 0.42f, 0.75f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, domeR, paint);
        paint.setShader(null);
        // A user-chosen shutter pattern still shows on the dome,
        // faint indigo, under the amber ring/dot.
        if (!TactileTheme.SHUTTER_PATTERN_SOLID.equals(pattern)) {
            canvas.save();
            final Path clip = new Path();
            clip.addCircle(cx, cy, domeR, Path.Direction.CW);
            canvas.clipPath(clip);
            drawShutterPattern(canvas, cx, cy, domeR,
                    cream ? 0x335C3A1E : 0x332A3468);
            canvas.restore();
        }
        // Amber inner ring + centre dot: the only amber on the key.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(2f));
        paint.setColor(theme.retroWayfinding());
        paint.setShadowLayer(dp(5f), 0f, 0f,
                theme.retroWayfinding());
        canvas.drawCircle(cx, cy, domeR - dp(1f), paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new RadialGradient(cx - dp(2f), cy - dp(2f),
                dp(8f),
                new int[]{cream ? 0xFFFFD9B0 : 0xFFFFE9BB,
                        theme.retroWayfinding(),
                        cream ? 0xFFB34A00 : 0xFF9C6700},
                new float[]{0f, 0.62f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, dp(5.5f) * discScale, paint);
        paint.setShader(null);
        paint.clearShadowLayer();
    }

    /** Draw the shutter pattern inside the core disc (the caller
     *  clips to the disc). All geometry is relative to the disc
     *  radius r, so the pattern tracks the press scale. */
    private void drawShutterPattern(Canvas canvas, float cx, float cy,
            float r, int color) {
        paint.setColor(color);
        switch (pattern) {
            case TactileTheme.SHUTTER_PATTERN_DOTS: {
                // Halftone dots (Pop panel's staggered layout), 8dp
                // apart, 1.2dp radius, faint.
                paint.setStyle(Paint.Style.FILL);
                final float step = dp(8f);
                final float dotR = dp(1.2f);
                int row = 0;
                for (float y = cy - r + step / 2f; y <= cy + r;
                        y += step, row++) {
                    final float xOff = (row % 2 == 0) ? 0f : step / 2f;
                    for (float x = cx - r + step / 2f + xOff;
                            x <= cx + r; x += step) {
                        canvas.drawCircle(x, y, dotR, paint);
                    }
                }
                break;
            }
            case TactileTheme.SHUTTER_PATTERN_RINGS: {
                // Three thin concentric rings.
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, dp(1f)));
                canvas.drawCircle(cx, cy, r * 0.30f, paint);
                canvas.drawCircle(cx, cy, r * 0.60f, paint);
                canvas.drawCircle(cx, cy, r * 0.88f, paint);
                break;
            }
            case TactileTheme.SHUTTER_PATTERN_STAR: {
                // One centre star + three small stars (Pop's
                // starburst flourish, shrunk onto the key).
                paint.setStyle(Paint.Style.FILL);
                canvas.drawPath(starPath(cx, cy, r * 0.30f), paint);
                canvas.drawPath(starPath(
                        cx + r * 0.55f, cy - r * 0.45f, r * 0.11f), paint);
                canvas.drawPath(starPath(
                        cx - r * 0.58f, cy + r * 0.30f, r * 0.10f), paint);
                canvas.drawPath(starPath(
                        cx + r * 0.30f, cy + r * 0.58f, r * 0.09f), paint);
                break;
            }
            case TactileTheme.SHUTTER_PATTERN_CHECKER: {
                // Fine checkerboard, centre only (never to the edge):
                // a square of half-side 0.55r, 4dp cells.
                paint.setStyle(Paint.Style.FILL);
                final float cell = dp(4f);
                final float half = r * 0.55f;
                int iy = 0;
                for (float y = cy - half; y < cy + half; y += cell, iy++) {
                    int ix = 0;
                    for (float x = cx - half; x < cx + half;
                            x += cell, ix++) {
                        if ((ix + iy) % 2 == 0) {
                            canvas.drawRect(x, y,
                                    Math.min(x + cell, cx + half),
                                    Math.min(y + cell, cy + half), paint);
                        }
                    }
                }
                break;
            }
            case TactileTheme.SHUTTER_PATTERN_STRIPES: {
                // 45-degree thin stripes, 2dp wide, 6dp apart,
                // clipped to the disc by the caller.
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, dp(2f)));
                final float step = dp(6f);
                for (float d = -2f * r; d <= 2f * r; d += step) {
                    canvas.drawLine(cx - r + d, cy - r,
                            cx + r + d, cy + r, paint);
                }
                break;
            }
            default:
                break;
        }
    }

    /** A 4-point star (sparkle) path centred at (cx, cy) with outer
     *  radius r -- the same flourish M3SegmentedView draws on the
     *  Pop selected segment. */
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
