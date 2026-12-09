package app.spektralab;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * Phase 3: the exposure-compensation dial wheel (EV Dial).
 *
 * <p>A 2.5D toothed cylinder, drawn with plain Canvas: vertical gear teeth
 * whose screen position, width and brightness follow a cylinder projection
 * (x = R * sin(angle), brightness ~ cos(angle)), so dragging the dial
 * really looks like turning a cylinder. No click-to-cycle anywhere: the
 * finger drags continuously from -2.0 to +2.0 EV, detents every 0.3 EV
 * (plus the +/-2.0 end stops), each detent crossed gives one ratchet
 * haptic tick (HapticFeedbackConstants.TEXT_HANDLE_MOVE on API 27+, a
 * plain key tick below that), and on release the value snaps to the
 * nearest detent.
 *
 * <p>Layout inside the view (top to bottom): the value readout ("EV +0.3"),
 * the cylinder, and a fixed scale with ticks at every detent, labels at
 * -2 / -1 / 0 / +1 / +2, and a triangle marking the current value.
 *
 * <p>In manual exposure (shutter or ISO set) the dial is dimmed, shows
 * "手动曝光", and ignores drags -- exposure compensation is an auto-exposure
 * control and has nothing to compensate in manual mode.
 */
public class EvDialView extends View {

    /** Detents: 0.3 EV apart, with the +/-2.0 end stops. */
    public static final float[] DETENTS = {
            -2.0f, -1.8f, -1.5f, -1.2f, -0.9f, -0.6f, -0.3f, 0f,
            0.3f, 0.6f, 0.9f, 1.2f, 1.5f, 1.8f, 2.0f,
    };
    public static final float EV_MIN = -2.0f;
    public static final float EV_MAX = 2.0f;

    /** Drag sensitivity: how many dp of finger travel make 1.0 EV. */
    private static final float DP_PER_EV = 90f;
    /** Cylinder rotation per EV, in degrees. */
    private static final float DEG_PER_EV = 40f;

    public interface OnEvChangeListener {
        void onEvChanged(float ev);
    }

    private CameraSkin skin = CameraSkin.of(CameraSkin.Theme.HAZE,
            CameraSkin.Chassis.CAPSULE);
    private OnEvChangeListener listener;

    /** The snapped value (what the camera uses). */
    private float ev = 0f;
    /** The value under the finger while dragging, or the snap animation's
     *  current value. */
    private float shownEv = 0f;
    private boolean dragging = false;
    private boolean manual = false;
    private float downX;
    private float dragStartEv;
    private int lastDetent = -1;
    private ValueAnimator snapAnimator;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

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
    }

    public void setSkin(CameraSkin skin) {
        if (skin != null) this.skin = skin;
        invalidate();
    }

    public void setOnEvChangeListener(OnEvChangeListener listener) {
        this.listener = listener;
    }

    /** The snapped value, in EV. */
    public float getEv() {
        return ev;
    }

    /** Set the value from outside (page entry, or a stored setting). No
     *  listener call: the caller already owns the value. */
    public void setEv(float ev) {
        cancelSnap();
        this.ev = clampEv(ev);
        this.shownEv = this.ev;
        lastDetent = nearestDetent(this.ev);
        invalidate();
    }

    /** Manual exposure: dim the dial, show "手动曝光", ignore drags. */
    public void setManual(boolean manual) {
        this.manual = manual;
        invalidate();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private static float clampEv(float ev) {
        if (ev < EV_MIN) return EV_MIN;
        if (ev > EV_MAX) return EV_MAX;
        return ev;
    }

    private static int nearestDetent(float ev) {
        int best = 0;
        float bestDiff = Float.MAX_VALUE;
        for (int i = 0; i < DETENTS.length; i++) {
            final float diff = Math.abs(DETENTS[i] - ev);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = i;
            }
        }
        return best;
    }

    private void cancelSnap() {
        if (snapAnimator != null) {
            snapAnimator.cancel();
            snapAnimator = null;
        }
    }

    /** One ratchet tick when the finger crosses a detent. */
    private void noteDetent(int detent) {
        if (detent == lastDetent) return;
        lastDetent = detent;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            performHapticFeedback(HapticFeedbackConstants.TEXT_HANDLE_MOVE);
        } else {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        }
    }

    /** Report the value, but only when the displayed tenth changed -- a
     *  touch stream fires ~60-120 events a second and the preview request
     *  does not need to be rebuilt for every one of them. */
    private float lastReported = Float.NaN;

    private void report(float value) {
        final float rounded = Math.round(value * 10f) / 10f;
        if (Float.isNaN(lastReported) || rounded != lastReported) {
            lastReported = rounded;
            if (listener != null) listener.onEvChanged(rounded);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled() || manual) return false;
        final float x = event.getX();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                cancelSnap();
                dragging = true;
                downX = x;
                dragStartEv = ev;
                shownEv = ev;
                lastDetent = nearestDetent(ev);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!dragging) return false;
                shownEv = clampEv(dragStartEv + (x - downX) / dp(DP_PER_EV));
                noteDetent(nearestDetent(shownEv));
                report(shownEv);
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (!dragging) return false;
                dragging = false;
                final float target = DETENTS[nearestDetent(shownEv)];
                final float from = shownEv;
                if (Math.abs(target - from) < 0.001f) {
                    ev = target;
                    shownEv = target;
                    report(ev);
                    invalidate();
                    return true;
                }
                cancelSnap();
                snapAnimator = ValueAnimator.ofFloat(from, target);
                snapAnimator.setDuration(120);
                snapAnimator.setInterpolator(new DecelerateInterpolator());
                snapAnimator.addUpdateListener(a -> {
                    shownEv = (Float) a.getAnimatedValue();
                    noteDetent(nearestDetent(shownEv));
                    invalidate();
                });
                snapAnimator.addListener(new android.animation.AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(android.animation.Animator a) {
                        ev = target;
                        shownEv = target;
                        report(ev);
                        invalidate();
                    }
                });
                snapAnimator.start();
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

        // --- value readout (top) ---
        final float readoutH = dp(22);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(dp(15));
        paint.setFakeBoldText(true);
        if (manual) {
            paint.setColor(skin.textDim);
            canvas.drawText("手动曝光", w / 2f, readoutH - dp(6), paint);
        } else {
            paint.setColor(skin.text);
            canvas.drawText("EV " + CameraSettings.evLabel(shownEv),
                    w / 2f, readoutH - dp(6), paint);
        }
        paint.setFakeBoldText(false);

        // --- cylinder (middle) ---
        final float cylTop = readoutH + dp(2);
        final float cylH = dp(52);
        final float cylBottom = cylTop + cylH;
        final float radius = dp(10);
        rect.set(dp(8), cylTop, w - dp(8), cylBottom);
        // Body: vertical gradient, dark at the edges, lighter in the middle
        // -- the cylinder's curvature.
        final LinearGradient bodyGrad = new LinearGradient(0, cylTop, 0, cylBottom,
                new int[]{skin.dial, skin.bodyLight, skin.dial},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
        paint.setShader(bodyGrad);
        paint.setAlpha(manual ? 120 : 255);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setShader(null);
        paint.setAlpha(255);

        // Gear teeth: stripes evenly spaced in cylinder angle, projected to
        // screen x with x = R * sin(angle) and brightness ~ cos(angle).
        final float cx = w / 2f;
        final float projR = w * 0.55f;
        final float offsetDeg = shownEv * DEG_PER_EV;
        final float spacingDeg = skin.dialTeethChunky() ? 15f : 8f;
        final float toothW = dp(skin.dialTeethChunky() ? 7f : 4f);
        canvas.save();
        // Clip the teeth to the cylinder body.
        final android.graphics.Path clip = new android.graphics.Path();
        clip.addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW);
        canvas.clipPath(clip);
        for (float a = -90f; a <= 90f; a += spacingDeg) {
            final float ang = a + offsetDeg;
            if (ang < -85f || ang > 85f) continue;
            final double rad = Math.toRadians(ang);
            final float cos = (float) Math.cos(rad);
            if (cos <= 0.05f) continue;
            final float sx = cx + projR * (float) Math.sin(rad);
            final float halfW = Math.max(dp(1), toothW * cos / 2f);
            // Tooth: bright ridge on its left edge, dark groove on its right.
            paint.setColor(skin.dialStripe);
            paint.setAlpha(manual ? 60 : (int) (50 + 205 * cos));
            canvas.drawRect(sx - halfW, cylTop, sx + halfW, cylBottom, paint);
            paint.setColor(0xFF000000);
            paint.setAlpha(manual ? 30 : (int) (30 + 90 * cos));
            canvas.drawRect(sx + halfW, cylTop, sx + halfW + dp(1.5f), cylBottom, paint);
        }
        paint.setAlpha(255);
        // Top highlight + bottom shade: the 2.5D cylinder light.
        final LinearGradient hi = new LinearGradient(0, cylTop, 0, cylTop + cylH * 0.35f,
                new int[]{0x33FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP);
        paint.setShader(hi);
        canvas.drawRect(rect.left, cylTop, rect.right, cylTop + cylH * 0.35f, paint);
        final LinearGradient lo = new LinearGradient(0, cylBottom - cylH * 0.35f, 0, cylBottom,
                new int[]{0x00000000, 0x40000000}, null, Shader.TileMode.CLAMP);
        paint.setShader(lo);
        canvas.drawRect(rect.left, cylBottom - cylH * 0.35f, rect.right, cylBottom, paint);
        paint.setShader(null);
        canvas.restore();

        // Cylinder edge: groove outline + a centre marker.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));
        paint.setColor(skin.groove);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(skin.label);
        final float mx = w / 2f;
        final android.graphics.Path marker = new android.graphics.Path();
        marker.moveTo(mx - dp(5), cylTop - dp(1));
        marker.lineTo(mx + dp(5), cylTop - dp(1));
        marker.lineTo(mx, cylTop + dp(6));
        marker.close();
        canvas.drawPath(marker, paint);

        // --- fixed scale (bottom) ---
        final float scaleY = cylBottom + dp(12);
        final float pad = dp(16);
        final float scaleW = w - pad * 2;
        paint.setColor(skin.textDim);
        paint.setStrokeWidth(dp(1));
        canvas.drawLine(pad, scaleY, w - pad, scaleY, paint);
        paint.setTextSize(dp(10));
        paint.setTextAlign(Paint.Align.CENTER);
        for (int i = 0; i < DETENTS.length; i++) {
            final float sx = pad + (DETENTS[i] - EV_MIN) / (EV_MAX - EV_MIN) * scaleW;
            final boolean major = DETENTS[i] == -2f || DETENTS[i] == -1f
                    || DETENTS[i] == 0f || DETENTS[i] == 1f || DETENTS[i] == 2f;
            canvas.drawLine(sx, scaleY, sx, scaleY + (major ? dp(6) : dp(3)), paint);
            if (major) {
                canvas.drawText(String.valueOf((int) DETENTS[i]),
                        sx, scaleY + dp(15), paint);
            }
        }
        // Current-value triangle on the scale.
        final float ix = pad + (shownEv - EV_MIN) / (EV_MAX - EV_MIN) * scaleW;
        paint.setColor(manual ? skin.textDim : skin.label);
        final android.graphics.Path tri = new android.graphics.Path();
        tri.moveTo(ix - dp(5), scaleY + dp(2));
        tri.lineTo(ix + dp(5), scaleY + dp(2));
        tri.lineTo(ix, scaleY - dp(4));
        tri.close();
        canvas.drawPath(tri, paint);
        // Content height: readout 22 + gap 2 + cylinder 52 + gap 12 + scale
        // ~18 = ~106dp; the caller gives the view ~108dp.
    }
}
