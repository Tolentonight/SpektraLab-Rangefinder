package app.spektralab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.Choreographer;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * Phase 3 (polish): the exposure-compensation dial wheel (EV Dial),
 * translated from the HTML/CSS prototype.
 *
 * <p>What it looks like (prototype): a recessed horizontal well (38dp
 * tall, 12dp radius, well colour + inner recess) holding a gradient
 * cylinder (inset 2dp, 10dp radius, dialStart -&gt; dialMid -&gt; surface
 * -&gt; dialMid -&gt; dialEnd). A strip of tick marks (22dp pitch) slides
 * inside the cylinder; the current value sits under a fixed centre
 * reticle (2dp accent line + glow) with a caret triangle at the top.
 * No vertical gear teeth, no "grey iron fence" -- the ticks are thin
 * marks on a smooth cylinder.
 *
 * <p>How it moves (prototype, rAF spring + inertia): the dial keeps a
 * continuous target index, a continuous visual (smooth) index, and a
 * velocity. Dragging maps finger travel to the target (18dp per step)
 * and tracks velocity (exponential smoothing). On release the velocity
 * carries the dial (inertia, friction pow(0.04, dt), clamped to +/-14
 * steps/s) and then a spring settles it onto the nearest detent
 * (target += (snapped - target) * min(1, dt*16)). The visual index
 * chases the target with an exponential spring (stiffness 28 while
 * dragging, 18 after release). Crossing a detent fires one light
 * haptic tick ({@link HapticFeedbackConstants#TEXT_HANDLE_MOVE}).
 * The frame loop is Android's {@link Choreographer} (the rAF
 * equivalent) and it stops itself once the dial has settled, so it
 * costs nothing at rest.
 *
 * <p>Detents (prototype EV_STEPS, verbatim -- note the asymmetric
 * -1.7 / +1.8 near the ends): -2.0, -1.7, -1.5, -1.2, -0.9, -0.6,
 * -0.3, 0.0, 0.3, 0.6, 0.9, 1.2, 1.5, 1.8, 2.0. Index 7 is 0.0 EV.
 * The listener reports the interpolated EV (between detents while
 * sliding), throttled to 0.1 EV changes, so the readout chip in the
 * activity tracks the dial smoothly.
 *
 * <p>In manual exposure the dial dims and shows "手动曝光" and ignores
 * drags (the detail-pass rule: EV is AE-only).
 */
public class EvDialView extends View {

    /** Detents, prototype EV_STEPS verbatim. */
    public static final float[] EV_STEPS = {
            -2.0f, -1.7f, -1.5f, -1.2f, -0.9f, -0.6f, -0.3f,
            0.0f,
            0.3f, 0.6f, 0.9f, 1.2f, 1.5f, 1.8f, 2.0f
    };

    private static final int MAX_INDEX = EV_STEPS.length - 1;
    /** Finger travel per detent while dragging (prototype: 18px). */
    private static final float DP_PER_STEP = 18f;
    /** Visual tick pitch (prototype TICK_PITCH: 22px). */
    private static final float TICK_PITCH_DP = 22f;
    /** Release velocity clamp, steps per second (prototype: +/-14). */
    private static final float MAX_VELOCITY = 14f;

    public interface OnEvChangeListener {
        void onEvChanged(float ev);
    }

    private CameraSkin skin;
    private OnEvChangeListener listener;

    private int evIndex = 7;          // snapped detent (7 == 0.0 EV)
    private float evSmoothIndex = 7f; // continuous visual index
    private float evTargetIndex = 7f; // continuous target index
    private float evVelocity = 0f;    // steps per second

    private boolean dragging = false;
    private float dragStartX = 0f;
    private float dragStartTarget = 7f;
    private float lastMoveX = 0f;
    private long lastMoveTime = 0L;

    private boolean manual = false;
    private float lastReportedTenth = Float.NaN;

    private final Choreographer choreographer = Choreographer.getInstance();
    private long lastFrameTimeNs = 0L;
    private boolean loopRunning = false;

    private final Choreographer.FrameCallback frameCallback =
            new Choreographer.FrameCallback() {
                @Override
                public void doFrame(long frameTimeNanos) {
                    if (!loopRunning) return;
                    final float dt = frameDt(frameTimeNanos);
                    stepPhysics(dt);
                    invalidate();
                    if (stillMoving()) {
                        choreographer.postFrameCallback(this);
                    } else {
                        settle();
                    }
                }
            };

    public EvDialView(Context context) {
        super(context);
        init();
    }

    public EvDialView(Context context, AttributeSet attrs) {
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

    public void setOnEvChangeListener(OnEvChangeListener listener) {
        this.listener = listener;
    }

    /** Set the value programmatically (stored setting changed). Snaps to
     *  the nearest detent and applies it at once, no animation. */
    public void setEv(float ev) {
        final int idx = nearestIndex(ev);
        evIndex = idx;
        evTargetIndex = idx;
        evSmoothIndex = idx;
        evVelocity = 0f;
        report();
        invalidate();
    }

    /** Current snapped EV value. */
    public float getEv() {
        return EV_STEPS[evIndex];
    }

    /** Manual exposure: dim the dial, show "手动曝光", ignore drags. */
    public void setManual(boolean manual) {
        if (this.manual != manual) {
            this.manual = manual;
            invalidate();
        }
    }

    private static int nearestIndex(float ev) {
        int best = 0;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < EV_STEPS.length; i++) {
            final float d = Math.abs(EV_STEPS[i] - ev);
            if (d < bestD) {
                bestD = d;
                best = i;
            }
        }
        return best;
    }

    /** Interpolated EV between detents, for the readout. */
    private float interpolatedEv() {
        final float c = Math.max(0f, Math.min(MAX_INDEX, evSmoothIndex));
        final int lo = (int) Math.floor(c);
        final int hi = (int) Math.ceil(c);
        if (lo == hi) return EV_STEPS[lo];
        final float frac = c - lo;
        return EV_STEPS[lo] + (EV_STEPS[hi] - EV_STEPS[lo]) * frac;
    }

    private void report() {
        if (listener == null) return;
        final float ev = interpolatedEv();
        final float tenth = Math.round(ev * 10f) / 10f;
        if (Float.isNaN(lastReportedTenth) || tenth != lastReportedTenth) {
            lastReportedTenth = tenth;
            listener.onEvChanged(tenth);
        }
    }

    private void tick() {
        performHapticFeedback(HapticFeedbackConstants.TEXT_HANDLE_MOVE);
    }

    // ------------------------------------------------------------------
    // Physics (prototype rAF loop, dt in seconds)
    // ------------------------------------------------------------------

    private float frameDt(long frameTimeNanos) {
        if (lastFrameTimeNs == 0L) {
            lastFrameTimeNs = frameTimeNanos;
            return 0.016f;
        }
        float dt = (frameTimeNanos - lastFrameTimeNs) / 1_000_000_000f;
        lastFrameTimeNs = frameTimeNanos;
        if (dt < 0.001f) dt = 0.001f;
        if (dt > 0.05f) dt = 0.05f;
        return dt;
    }

    private void stepPhysics(float dt) {
        if (!dragging) {
            if (Math.abs(evVelocity) > 0.002f) {
                // Inertia with friction damping.
                evTargetIndex += evVelocity * dt;
                evVelocity *= (float) Math.pow(0.04, dt);
                if (evTargetIndex < 0f) {
                    evTargetIndex = 0f;
                    evVelocity = 0f;
                } else if (evTargetIndex > MAX_INDEX) {
                    evTargetIndex = MAX_INDEX;
                    evVelocity = 0f;
                }
            } else {
                // Spring-settle onto the nearest detent.
                evVelocity = 0f;
                final int snapped = Math.max(0,
                        Math.min(MAX_INDEX, Math.round(evTargetIndex)));
                evTargetIndex += (snapped - evTargetIndex)
                        * Math.min(1f, dt * 16f);
                if (evIndex != snapped
                        && Math.abs(evTargetIndex - snapped) < 0.08f) {
                    evIndex = snapped;
                    tick();
                }
            }
        }

        // Detent crossing tick (also fires while dragging).
        final int nearest = Math.max(0,
                Math.min(MAX_INDEX, Math.round(evTargetIndex)));
        if (nearest != evIndex
                && Math.abs(evTargetIndex - nearest) < 0.16f) {
            evIndex = nearest;
            tick();
        }

        // Visual spring: the smooth index chases the target.
        final float stiffness = dragging ? 28f : 18f;
        final float blend = 1f - (float) Math.exp(-stiffness * dt);
        evSmoothIndex += (evTargetIndex - evSmoothIndex) * blend;

        report();
    }

    private boolean stillMoving() {
        return dragging
                || Math.abs(evVelocity) > 0.002f
                || Math.abs(evTargetIndex - evSmoothIndex) > 0.0015f
                || Math.abs(Math.round(evTargetIndex) - evTargetIndex)
                        > 0.002f;
    }

    private void settle() {
        loopRunning = false;
        final int snapped = Math.round(evTargetIndex);
        evSmoothIndex = snapped;
        evTargetIndex = snapped;
        evIndex = snapped;
        report();
        invalidate();
    }

    private void startLoop() {
        if (loopRunning) return;
        loopRunning = true;
        lastFrameTimeNs = 0L;
        choreographer.postFrameCallback(frameCallback);
    }

    @Override
    protected void onDetachedFromWindow() {
        loopRunning = false;
        choreographer.removeFrameCallback(frameCallback);
        super.onDetachedFromWindow();
    }

    // ------------------------------------------------------------------
    // Touch
    // ------------------------------------------------------------------

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (manual) return false;
        final float density = getResources().getDisplayMetrics().density;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragging = true;
                dragStartX = event.getX();
                dragStartTarget = evTargetIndex;
                lastMoveX = event.getX();
                lastMoveTime = SystemClock.uptimeMillis();
                evVelocity = 0f;
                getParent().requestDisallowInterceptTouchEvent(true);
                startLoop();
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (!dragging) return false;
                final long now = SystemClock.uptimeMillis();
                final float dt = Math.max(0.004f,
                        (now - lastMoveTime) / 1000f);
                final float dxFromStart = event.getX() - dragStartX;
                final float dxStep = event.getX() - lastMoveX;
                final float continuous = dragStartTarget
                        + dxFromStart / (DP_PER_STEP * density);
                evTargetIndex = Math.max(0f,
                        Math.min(MAX_INDEX, continuous));
                final float instantVel =
                        (dxStep / (DP_PER_STEP * density)) / dt;
                evVelocity = evVelocity * 0.45f + instantVel * 0.55f;
                lastMoveX = event.getX();
                lastMoveTime = now;
                startLoop();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (!dragging) return false;
                dragging = false;
                evVelocity = Math.max(-MAX_VELOCITY,
                        Math.min(MAX_VELOCITY, evVelocity));
                getParent().requestDisallowInterceptTouchEvent(false);
                startLoop();
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    // ------------------------------------------------------------------
    // Drawing
    // ------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        final CameraSkin s = skin;
        if (s == null) return;
        final float density = getResources().getDisplayMetrics().density;
        final float w = getWidth();
        final float h = getHeight();
        if (w <= 0 || h <= 0) return;

        final RectF well = new RectF(0, 0, w, h);
        final float wellR = density * 12f;
        TactileStyle.drawWell(canvas, well, wellR, density, s);

        // Cylinder: inset 2dp, horizontal gradient dialStart -> dialMid
        // -> surface -> dialMid -> dialEnd.
        final float inset = density * 2f;
        final RectF cyl = new RectF(inset, inset, w - inset, h - inset);
        final float cylR = density * 10f;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setShader(new LinearGradient(cyl.left, 0, cyl.right, 0,
                new int[]{s.dialStart, s.dialMid, s.surface, s.dialMid,
                        s.dialEnd},
                new float[]{0f, 0.22f, 0.5f, 0.78f, 1f},
                Shader.TileMode.CLAMP));
        paint.setShadowLayer(density * 5f, 0, density * 2f, 0x52000000);
        canvas.drawRoundRect(cyl, cylR, cylR, paint);
        paint.clearShadowLayer();
        paint.setShader(null);
        // Cylinder top highlight + bottom shade (its own inset shadows).
        paint.setShader(new LinearGradient(0, cyl.top, 0,
                cyl.top + cyl.height() * 0.4f,
                0x5CFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(cyl, cylR, cylR, paint);
        paint.setShader(new LinearGradient(0,
                cyl.bottom - cyl.height() * 0.4f, 0, cyl.bottom,
                0x00000000, 0x59000000, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(cyl, cylR, cylR, paint);
        paint.setShader(null);

        // Tick strip, clipped to the cylinder.
        TactileStyle.clipRoundRect(canvas, cyl, cylR);
        final float cx = w / 2f;
        final float pitch = TICK_PITCH_DP * density;
        final float top = cyl.top + density * 4f;
        final float bottom = cyl.bottom - density * 4f;
        for (int i = 0; i < EV_STEPS.length; i++) {
            final float x = cx + (i - evSmoothIndex) * pitch;
            if (x < -pitch || x > w + pitch) continue;
            final boolean isZero = Math.abs(EV_STEPS[i]) < 0.01f;
            final boolean isMajor = (i % 2 == 1);
            final float markW = density * (isZero || isMajor ? 2f : 1.5f);
            final float markH = density * (isZero ? 15f
                    : isMajor ? 13f : 8f);
            final float markTop = cyl.top
                    + (cyl.height() - markH) / 2f;
            paint.setColor(isZero ? s.accentSecondary
                    : isMajor ? s.text : s.dialTick);
            paint.setAlpha(isZero ? 255 : isMajor ? 191 : 255);
            final float hw = markW / 2f;
            canvas.drawRoundRect(
                    new RectF(x - hw, markTop, x + hw, markTop + markH),
                    hw, hw, paint);
        }
        paint.setAlpha(255);
        canvas.restore();

        // Centre reticle: 2dp accent line + glow, full cylinder height.
        paint.setColor(s.accentSecondary);
        paint.setAlpha(102);
        canvas.drawRect(cx - density * 3f, cyl.top,
                cx + density * 3f, cyl.bottom, paint);
        paint.setAlpha(255);
        canvas.drawRect(cx - density, cyl.top,
                cx + density, cyl.bottom, paint);

        // Centre caret: triangle at the top, pointing down.
        final float caretHalf = density * 5f;
        final float caretH = density * 6f;
        final android.graphics.Path caret = new android.graphics.Path();
        caret.moveTo(cx - caretHalf, 0);
        caret.lineTo(cx + caretHalf, 0);
        caret.lineTo(cx, caretH);
        caret.close();
        canvas.drawPath(caret, paint);

        if (manual) {
            // Dim the dial and label it, per the detail-pass rule.
            paint.setColor(0x80000000);
            canvas.drawRoundRect(well, wellR, wellR, paint);
            paint.setColor(s.text);
            paint.setTextSize(density * 13f);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setFakeBoldText(true);
            canvas.drawText("手动曝光", cx, h / 2f + density * 5f, paint);
            paint.setFakeBoldText(false);
        }
    }
}
