package app.spektralab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

/**
 * The viewfinder overlay -- guides and the level indicator.
 *
 * <p>Material You restyle: flat, no glow, no amber (the Console
 * 2001 skin is the deliberate exception: its frameLine/levelLine
 * are amber wayfinding, the focus box and level reference segments
 * follow, and the angle badge is a carbon LED pill with amber
 * digits via the inverse roles). The grid is the
 * skin's frameLine with a dark halo, so it reads on any scene (a flat
 * onSurface line vanished at night); the level line and centre dot are
 * the skin's levelLine; the angle badge is an inverseSurface pill with
 * inverseOnSurface text.
 *
 * <p>Phase 4: a rangefinder-style edge gradient shadow (vignette)
 * darkens the viewfinder's edges over the live preview, drawn first
 * so the grid and level stay crisp on top of it.
 *
 * <p>Transparent, drawn over the live preview. Two optional aids, both
 * toggled from the camera settings sheet:
 *
 * <ul>
 *   <li>Grid: 3x3 thirds lines (the golden-ratio mode is still
 *       supported by the code but the settings UI offers only on/off).</li>
 *   <li>Level: a horizontal line (60% of the width, 1.5dp, primary)
 *       with a centre dot, rotated by the device's roll angle (from
 *       the accelerometer, smoothed), so it stays level with the
 *       horizon while the phone tilts. An angle badge sits at the
 *       bottom-right (e.g. "+3.5°"). Phase 6: when the roll enters
 *       level (see LEVEL_ENTER_DEG / LEVEL_EXIT_DEG) the line and
 *       the dot turn green, and the activity is told once through
 *       OnLevelOkListener (it buzzes on entry) -- the overlay itself
 *       never vibrates. fix108: the level baseline is the current
 *       orientation bucket's centre (landscape level is roll ~±90°),
 *       the badge shows the deviation from that centre, and two
 *       fixed reference segments run from the viewfinder edges to
 *       the active line's endpoints (horizontal in portrait buckets,
 *       vertical in landscape) -- at level the three read as one
 *       continuous line.</li>
 * </ul>
 *
 * <p>The view never consumes touches (no onTouchEvent override, not
 * clickable), so the preview underneath keeps its touches.
 */
public class CameraOverlayView extends View {

    public static final int GRID_OFF = 0;
    public static final int GRID_THIRDS = 1;
    public static final int GRID_GOLDEN = 2;

    private M3Theme theme = null;

    private int gridMode = GRID_OFF;
    private boolean levelEnabled = false;
    /** Smoothed roll, in degrees (positive = tilted right). */
    private float rollDeg = 0f;
    /** fix108: the orientation bucket the level baseline follows
     *  (the same OrientationEventListener value the activity feeds
     *  the capture orientation and the direction indicator -- 0
     *  upright, 90 top-to-left, 180 upside-down, 270 top-to-right).
     *  The level test and the angle badge use the deviation from
     *  this bucket's centre, so landscape and upside-down can reach
     *  level too; the old test (|roll| <= 1°) only ever fired in
     *  upright portrait. */
    private int orientationBucket = 0;
    /** The smoothed roll's deviation from the bucket centre, in
     *  degrees -- what the angle badge shows. */
    private float rollDeviationDeg = 0f;

    /** Phase 6 level feedback: the line and the dot turn this green
     *  while the roll is level (Material Green 500 -- it reads on
     *  bright sky and dark night alike, and green is the universal
     *  "level" signal). */
    private static final int LEVEL_OK_COLOR = 0xFF4CAF50;
    /** Phase 6 level feedback, hysteresis: the roll counts as level
     *  once it is within 1° of the horizon, and only stops counting
     *  once it is past 2°. The 1° dead band between the two sits far
     *  above the sensor noise (~0.1-0.3°, and the roll is low-passed
     *  on top of that), so the line cannot flicker green at the
     *  boundary and the buzz cannot fire twice for one levelling. */
    private static final float LEVEL_ENTER_DEG = 1.0f;
    private static final float LEVEL_EXIT_DEG = 2.0f;
    /** True while the roll is level (see the hysteresis above). */
    private boolean levelOk = false;
    /** Phase 6 level feedback: told once on each level entry and
     *  exit (never repeatedly while level is held). Set by the
     *  activity; the activity buzzes on entry. */
    public interface OnLevelOkListener {
        void onLevelOk(boolean levelOk);
    }
    private OnLevelOkListener onLevelOkListener;

    public void setOnLevelOkListener(OnLevelOkListener listener) {
        this.onLevelOkListener = listener;
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** Rangefinder vignette, rebuilt only when the size changes. */
    private final Paint vignettePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private RadialGradient vignetteShader;
    private int vignetteW;
    private int vignetteH;

    /** Tap-to-focus box: 0 idle, 1 showing (shrinking in), 2 locked,
     *  3 failed. The box is corner brackets only -- a full square
     *  would read as a heavy outline, against the tactile style's
     *  restrained lines. */
    private static final int FOCUS_IDLE = 0;
    private static final int FOCUS_SHOWING = 1;
    private static final int FOCUS_LOCKED = 2;
    private static final int FOCUS_FAILED = 3;
    private int focusState = FOCUS_IDLE;
    private float focusX;
    private float focusY;
    private long focusStartMs;
    /** 0 = not fading; otherwise the time the fade started. */
    private long focusFadeStartMs;
    private final Runnable focusFadeRunnable = () -> {
        focusFadeStartMs = SystemClock.uptimeMillis();
        postInvalidate();
    };

    public CameraOverlayView(Context context) {
        super(context);
        init();
    }

    public CameraOverlayView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        setBackgroundColor(0x00000000);
    }

    public void setTheme(M3Theme theme) {
        if (theme != null) this.theme = theme;
        invalidate();
    }

    public void setGridMode(int gridMode) {
        this.gridMode = gridMode;
        invalidate();
    }

    public void setLevelEnabled(boolean levelEnabled) {
        this.levelEnabled = levelEnabled;
        if (!levelEnabled) {
            // The sensor is unregistered with the switch, so no more
            // roll arrives: drop the level state, so re-enabling
            // re-arms the entry buzz instead of resuming a stale one.
            levelOk = false;
        }
        invalidate();
    }

    /** fix108: the roll at level for an orientation bucket --
     *  upright 0°, top-to-left -90°, upside-down ±180°,
     *  top-to-right +90° (the #108 landscape screenshot showed the
     *  badge at +88.6° while level with the top to the right). */
    private static float bucketCentreDeg(int bucket) {
        switch (bucket) {
            case 90: return -90f;
            case 180: return 180f;
            case 270: return 90f;
            default: return 0f;
        }
    }

    /** fix108: set the orientation bucket the level baseline
     *  follows. Unknown values fall back to upright. The next roll
     *  reading re-evaluates the level state against the new centre;
     *  this only repaints, so the fixed reference segments turn with
     *  the bucket at once. */
    public void setOrientationBucket(int bucket) {
        final int b = (bucket == 90 || bucket == 180 || bucket == 270)
                ? bucket : 0;
        if (b == orientationBucket) return;
        orientationBucket = b;
        postInvalidate();
    }

    /** Feed the roll angle (degrees). Low-passed here; redraws only when
     *  the smoothed value actually moved, so a 60 Hz sensor stream does
     *  not repaint the overlay 60 times a second for nothing.
     *  postInvalidate: the sensor callback may arrive off the UI thread.
     *
     *  <p>Phase 6 level feedback: the level state is evaluated on the
     *  smoothed roll with hysteresis (enter within 1°, leave past 2°)
     *  and the listener is told only on a transition -- never while
     *  level is held, so the entry buzz fires exactly once per
     *  levelling. The notification is posted (the sensor callback
     *  may arrive off the UI thread), carrying the transition's own
     *  value, not the field's -- a later transition must not rewrite
     *  an earlier one still in the queue.
     *
     *  <p>fix108: the test runs on the deviation from the current
     *  orientation bucket's centre (see bucketCentreDeg), not on the
     *  absolute roll -- landscape level is roll ~±90°, upside-down
     *  ~±180°, and the old |roll| test could never fire there. The
     *  smoothing is wrap-aware: near ±180 (upside-down) the raw roll
     *  flips sign on sensor noise, and a naive average would swing
     *  through 0 and never settle -- the low-pass averages the
     *  shortest angular step instead, which is algebraically the
     *  same 0.8/0.2 filter away from the wrap. */
    public void setRoll(float deg) {
        float step = deg - rollDeg;
        while (step > 180f) step -= 360f;
        while (step < -180f) step += 360f;
        float next = rollDeg + step * 0.2f;
        while (next > 180f) next -= 360f;
        while (next <= -180f) next += 360f;
        if (Math.abs(next - rollDeg) > 0.15f) {
            rollDeg = next;
            postInvalidate();
        } else {
            rollDeg = next;
        }
        float dev = rollDeg - bucketCentreDeg(orientationBucket);
        while (dev > 180f) dev -= 360f;
        while (dev < -180f) dev += 360f;
        rollDeviationDeg = dev;
        final boolean nowOk = levelOk
                ? Math.abs(dev) <= LEVEL_EXIT_DEG
                : Math.abs(dev) <= LEVEL_ENTER_DEG;
        if (nowOk != levelOk) {
            levelOk = nowOk;
            final boolean report = nowOk;
            post(() -> {
                if (onLevelOkListener != null) {
                    onLevelOkListener.onLevelOk(report);
                }
            });
        }
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    /** Show the tap-focus box at (x, y) in this view's coordinates:
     *  white corner brackets, shrinking in from 1.25x. Any previous
     *  box is replaced. Thread-safe: the AF callback runs off the UI
     *  thread, so this uses postInvalidate. */
    public void showFocusBox(float x, float y) {
        removeCallbacks(focusFadeRunnable);
        focusX = x;
        focusY = y;
        focusState = FOCUS_SHOWING;
        focusStartMs = SystemClock.uptimeMillis();
        focusFadeStartMs = 0;
        postInvalidate();
    }

    /** The AF result: accent when locked, soft red when it missed.
     *  The box fades out ~1.6 s later. A no-op when no box is showing. */
    public void setFocusLocked(boolean locked) {
        if (focusState == FOCUS_IDLE) return;
        focusState = locked ? FOCUS_LOCKED : FOCUS_FAILED;
        removeCallbacks(focusFadeRunnable);
        postDelayed(focusFadeRunnable, 1600);
        postInvalidate();
    }

    /** Hide the box at once (zoom change, MF switch, camera close). */
    public void hideFocusBox() {
        removeCallbacks(focusFadeRunnable);
        focusState = FOCUS_IDLE;
        focusFadeStartMs = 0;
        postInvalidate();
    }

    /** Rangefinder edge shadow: clear in the middle, darkening
     *  towards the edges, corners darkest. Radius 0.68x the long
     *  side. Outer stop is 40% black (was 25%): on device the
     *  old gradient was invisible -- corners now reach ~34% black
     *  and the middle of each edge ~20%, a visible rangefinder
     *  frame shadow, not just a corner tint. */
    private void ensureVignette(int w, int h) {
        if (vignetteShader != null && vignetteW == w
                && vignetteH == h) {
            return;
        }
        vignetteW = w;
        vignetteH = h;
        final float cx = w / 2f;
        final float cy = h / 2f;
        final float r = Math.max(w, h) * 0.68f;
        vignetteShader = new RadialGradient(cx, cy, r,
                new int[]{0x00000000, 0x00000000, 0x66000000},
                new float[]{0f, 0.45f, 1f},
                Shader.TileMode.CLAMP);
        vignettePaint.setShader(vignetteShader);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        final int w = getWidth();
        final int h = getHeight();
        if (w <= 0 || h <= 0) return;

        // --- rangefinder edge shadow, under everything else ---
        ensureVignette(w, h);
        canvas.drawRect(0, 0, w, h, vignettePaint);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));

        // --- grid: frame-line colour with a dark halo, so it reads on
        // any scene. The old flat onSurface line vanished against a
        // dark night scene (build #51 feedback). White alone would
        // vanish against a bright sky, so each line is drawn twice: a
        // 3dp dark halo underneath and a 1dp frame-line core on top.
        // No scene sampling needed, no lag, contrast in every light.
        // The core colour is the skin's frameLine (white by default;
        // the custom palette and workshop skins can set it). ---
        if (gridMode != GRID_OFF) {
            final int frameLine = theme instanceof TactileTheme
                    ? ((TactileTheme) theme).frameLine : 0xCCFFFFFF;
            final float[] cuts = gridMode == GRID_GOLDEN
                    ? new float[]{0.382f, 0.618f}
                    : new float[]{1f / 3f, 2f / 3f};
            for (float c : cuts) {
                paint.setColor(0x66000000);
                paint.setStrokeWidth(dp(3));
                canvas.drawLine(w * c, 0, w * c, h, paint);
                canvas.drawLine(0, h * c, w, h * c, paint);
                paint.setColor(frameLine);
                paint.setStrokeWidth(dp(1));
                canvas.drawLine(w * c, 0, w * c, h, paint);
                canvas.drawLine(0, h * c, w, h * c, paint);
            }
        }

        // --- retro-hardware viewfinder furniture: wayfinding corner
        // brackets, centre rangefinder patch, bubble ring. Drawn
        // under the level line; other skins never see it. ---
        if (theme instanceof TactileTheme
                && ((TactileTheme) theme).console2001) {
            final int wf = ((TactileTheme) theme).retroWayfinding();
            final float inset = dp(26);
            final float arm = dp(30);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2.5f));
            paint.setStrokeCap(Paint.Cap.SQUARE);
            paint.setColor(wf);
            paint.setAlpha(235);
            paint.setShadowLayer(dp(4), 0f, 0f, wf);
            // TL / TR / BL / BR brackets.
            canvas.drawLine(inset, inset + arm, inset, inset, paint);
            canvas.drawLine(inset, inset, inset + arm, inset, paint);
            canvas.drawLine(w - inset - arm, inset, w - inset, inset,
                    paint);
            canvas.drawLine(w - inset, inset, w - inset, inset + arm,
                    paint);
            canvas.drawLine(inset, h - inset - arm, inset, h - inset,
                    paint);
            canvas.drawLine(inset, h - inset, inset + arm, h - inset,
                    paint);
            canvas.drawLine(w - inset - arm, h - inset, w - inset,
                    h - inset, paint);
            canvas.drawLine(w - inset, h - inset - arm, w - inset,
                    h - inset, paint);
            paint.clearShadowLayer();
            paint.setAlpha(255);
            // Centre patch: pale border + faint fill.
            final float pw = dp(74), ph = dp(52);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x1AFFF6E0);
            canvas.drawRoundRect(w / 2f - pw / 2f, h / 2f - ph / 2f,
                    w / 2f + pw / 2f, h / 2f + ph / 2f, dp(4), dp(4),
                    paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1.5f));
            paint.setColor(0xBFFFF0D2);
            canvas.drawRoundRect(w / 2f - pw / 2f, h / 2f - ph / 2f,
                    w / 2f + pw / 2f, h / 2f + ph / 2f, dp(4), dp(4),
                    paint);
            // Bubble ring at centre (level line passes through it).
            paint.setStrokeWidth(dp(2));
            paint.setColor(wf);
            paint.setShadowLayer(dp(3), 0f, 0f, wf);
            canvas.drawCircle(w / 2f, h / 2f, dp(5.5f), paint);
            paint.clearShadowLayer();
            paint.setStrokeCap(Paint.Cap.BUTT);
        }

        // --- level line (flat levelLine colour, centre dot, angle badge) ---
        // Phase 6: green while the roll is level (see LEVEL_OK_COLOR);
        // the line and the dot share this colour, so one change covers
        // both. The switch is instant -- no animation, so the green
        // reads as a state, not a transition. The level colour is the
        // skin's levelLine (its own field, so changing it never touches
        // the film card border, which reads accent).
        if (levelEnabled) {
            final int level;
            if (levelOk) {
                level = LEVEL_OK_COLOR;
            } else if (theme instanceof TactileTheme) {
                level = ((TactileTheme) theme).levelLine;
            } else if (theme != null) {
                level = theme.primary;
            } else {
                level = 0xFFFFFFFF;
            }
            final float cx = w / 2f;
            final float cy = h / 2f;
            final float half = w * 0.3f;
            canvas.save();
            canvas.rotate(-rollDeg, cx, cy);
            paint.setColor(level);
            paint.setStrokeWidth(dp(1.5f));
            canvas.drawLine(cx - half, cy, cx + half, cy, paint);
            // Centre dot: solid primary.
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(cx, cy, dp(4), paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1.5f));
            canvas.restore();

            // fix108: fixed reference segments. They run from the
            // viewfinder edges inward and meet the active line's
            // endpoints exactly when level: portrait buckets draw
            // horizontal segments at y=cy (left x 0..cx-half, right
            // cx+half..w); landscape buckets draw vertical segments
            // at x=cx (top y 0..cy-half, bottom cy+half..h). The
            // active line keeps its own length (half = w*0.3f) and
            // rotates with the absolute roll, so at level the three
            // segments read as one continuous line and a tilt visibly
            // breaks the active line away from them. Plain white at
            // ~60% opacity, the active line's width, never green.
            paint.setColor(theme instanceof TactileTheme
                    && ((TactileTheme) theme).console2001
                    ? (((TactileTheme) theme).retroWayfinding()
                            & 0x00FFFFFF) | 0x99000000
                    : 0x99FFFFFF);
            paint.setStrokeWidth(dp(1.5f));
            paint.setStyle(Paint.Style.STROKE);
            if (orientationBucket == 90 || orientationBucket == 270) {
                canvas.drawLine(cx, 0, cx, cy - half, paint);
                canvas.drawLine(cx, cy + half, cx, h, paint);
            } else {
                canvas.drawLine(0, cy, cx - half, cy, paint);
                canvas.drawLine(cx + half, cy, w, cy, paint);
            }

            // Angle badge, bottom-right (inverseSurface pill).
            // fix108: it shows the deviation from the current
            // bucket's centre, not the absolute roll -- landscape
            // level reads near 0°, not +88.6°.
            final String badge = String.format(java.util.Locale.US,
                    "%s%.1f°", rollDeviationDeg >= 0 ? "+" : "",
                    rollDeviationDeg);
            paint.setStyle(Paint.Style.FILL);
            paint.setTextSize(dp(10));
            AppFonts.applyToPaint(getContext(), paint, android.graphics.Typeface.BOLD);
            final float textW = paint.measureText(badge);
            final float padX = dp(8);
            final float padY = dp(4);
            final float bw = textW + padX * 2;
            final float bh = dp(10) + padY * 2;
            final float bx = w - dp(10) - bw;
            // Retro HUD occupies the bottom-right corner (speed /
            // aperture); stack the angle badge above it there so the
            // two never garble together. Other skins unchanged.
            final boolean retro = theme instanceof TactileTheme
                    && ((TactileTheme) theme).console2001;
            final float by = h - dp(10) - bh - (retro ? dp(24) : 0);
            paint.setColor(theme != null ? theme.inverseSurface : 0xFF000000);
            canvas.drawRoundRect(bx, by, bx + bw, by + bh,
                    dp(6), dp(6), paint);
            paint.setColor(theme != null ? theme.inverseOnSurface : 0xFFFFFFFF);
            paint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(badge, bx + bw / 2f,
                    by + bh / 2f + dp(10) * 0.35f, paint);
            AppFonts.applyToPaint(getContext(), paint, android.graphics.Typeface.NORMAL);
            paint.setTextAlign(Paint.Align.LEFT);
        }

        // --- tap-to-focus box: corner brackets, shrinking in ---
        if (focusState != FOCUS_IDLE) {
            final long now = SystemClock.uptimeMillis();
            // Scale: 1.25 -> 1.0 over the first 180 ms.
            final float t = Math.min(1f, (now - focusStartMs) / 180f);
            final float scale = 1.25f - 0.25f * t;
            // Alpha: 1 until the fade starts, then 1 -> 0 over 300 ms.
            float alpha = 1f;
            boolean fading = false;
            if (focusFadeStartMs > 0) {
                final float ft = (now - focusFadeStartMs) / 300f;
                if (ft >= 1f) {
                    focusState = FOCUS_IDLE;
                    focusFadeStartMs = 0;
                } else {
                    alpha = 1f - ft;
                    fading = true;
                }
            }
            if (focusState != FOCUS_IDLE) {
                final boolean console = theme instanceof TactileTheme
                        && ((TactileTheme) theme).console2001;
                final int color = focusState == FOCUS_LOCKED
                        ? (theme != null ? theme.primary : 0xFF4CAF50)
                        : focusState == FOCUS_FAILED
                                ? 0xFFE57373
                                : console ? ((TactileTheme) theme)
                                        .retroWayfinding()
                                        : 0xFFFFFFFF;
                final float half = dp(32) * scale;
                // Clamp the centre so the brackets never draw
                // half off-screen at the viewfinder's edges.
                final float cx = Math.max(half, Math.min(w - half, focusX));
                final float cy = Math.max(half, Math.min(h - half, focusY));
                final float arm = dp(16);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(2));
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setColor(color);
                paint.setAlpha((int) (alpha * 255));
                // Top-left.
                canvas.drawLine(cx - half, cy - half + arm, cx - half,
                        cy - half, paint);
                canvas.drawLine(cx - half, cy - half, cx - half + arm,
                        cy - half, paint);
                // Top-right.
                canvas.drawLine(cx + half - arm, cy - half, cx + half,
                        cy - half, paint);
                canvas.drawLine(cx + half, cy - half, cx + half,
                        cy - half + arm, paint);
                // Bottom-right.
                canvas.drawLine(cx + half, cy + half - arm, cx + half,
                        cy + half, paint);
                canvas.drawLine(cx + half, cy + half, cx + half - arm,
                        cy + half, paint);
                // Bottom-left.
                canvas.drawLine(cx - half + arm, cy + half, cx - half,
                        cy + half, paint);
                canvas.drawLine(cx - half, cy + half, cx - half,
                        cy + half - arm, paint);
                paint.setAlpha(255);
            }
            // Keep animating while the box is still shrinking in or
            // fading out; once settled it paints once and stops.
            if (focusState != FOCUS_IDLE && (t < 1f || fading)) {
                postInvalidateOnAnimation();
            }
        }
    }
}
