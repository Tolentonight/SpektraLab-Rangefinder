package app.spektralab;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * Phase 3 (polish): the film cartridge window (bottom deck, right),
 * translated from the HTML/CSS prototype (.film-canister-slot).
 *
 * <p>The current film as a miniature film box (FilmBoxArt) filling the
 * window (62dp tall, 14dp radius). No dark slot, no groove outline --
 * the window floats on the body with the soft outer shadow and a top
 * highlight, and the box art itself is the face. Pressing sinks the
 * window (2dp, 2dp) with the shadow shrinking.
 *
 * <p>Two gestures, no click-to-cycle (prototype thresholds):
 *
 * <ul>
 *   <li>Swipe left / right: the box follows the finger, and past 28dp
 *       it slides out; the activity swaps the film, and the new box
 *       slides in from the other side. One light haptic tick per
 *       switch.</li>
 *   <li>Tap (moved less than 22dp): opens the film drawer (the
 *       packaging-style second-level selector).</li>
 * </ul>
 */
public class FilmCartridgeView extends View {

    public interface OnFilmActionListener {
        /** Swipe: +1 is the next film, -1 the previous. The activity swaps
         *  the film (setFilm) and then calls animateIn(direction). */
        void onStepFilm(int direction);

        /** Tap: open the film drawer. */
        void onOpenDrawer();
    }

    private CameraSkin skin;
    private OnFilmActionListener listener;
    private FilmBoxArt.FilmInfo info;
    private boolean fast = false;

    /** Slide offset in px: 0 at rest, +/-width while a box exits/enters. */
    private float slideOffset = 0f;
    private ValueAnimator slideAnimator;
    private boolean switching = false;
    private boolean pressedState = false;

    private float downX;
    private float downY;
    private boolean dragging = false;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public FilmCartridgeView(Context context) {
        super(context);
        init();
    }

    public FilmCartridgeView(Context context, AttributeSet attrs) {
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

    public void setOnFilmActionListener(OnFilmActionListener listener) {
        this.listener = listener;
    }

    public void setFilm(FilmBoxArt.FilmInfo info) {
        this.info = info;
        invalidate();
    }

    public FilmBoxArt.FilmInfo getFilm() {
        return info;
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    /** Fast capture -- skip the slide animation on the cartridge window,
     *  so a swipe swaps the film at once. */
    public void setFast(boolean fast) {
        this.fast = fast;
    }

    /** Slide the new box in from the side it came from (called by the
     *  activity after setFilm, on a swipe). */
    public void animateIn(int direction) {
        cancelSlide();
        switching = false;
        if (fast) {
            slideOffset = 0f;
            invalidate();
            return;
        }
        final float w = getWidth();
        slideOffset = -direction * w;
        slideAnimator = ValueAnimator.ofFloat(slideOffset, 0f);
        slideAnimator.setDuration(160);
        slideAnimator.setInterpolator(new DecelerateInterpolator());
        slideAnimator.addUpdateListener(a -> {
            slideOffset = (Float) a.getAnimatedValue();
            invalidate();
        });
        slideAnimator.start();
    }

    /** Spring back to rest (a swipe that did not pass the threshold, or a
     *  step the activity refused). */
    public void springBack() {
        cancelSlide();
        switching = false;
        if (fast) {
            slideOffset = 0f;
            invalidate();
            return;
        }
        slideAnimator = ValueAnimator.ofFloat(slideOffset, 0f);
        slideAnimator.setDuration(140);
        slideAnimator.setInterpolator(new DecelerateInterpolator());
        slideAnimator.addUpdateListener(a -> {
            slideOffset = (Float) a.getAnimatedValue();
            invalidate();
        });
        slideAnimator.start();
    }

    private void cancelSlide() {
        if (slideAnimator != null) {
            slideAnimator.cancel();
            slideAnimator = null;
        }
    }

    private void setPressedState(boolean pressed) {
        if (pressedState == pressed) return;
        pressedState = pressed;
        final float d = getResources().getDisplayMetrics().density;
        animate().translationX(pressed ? d * 2f : 0f)
                .translationY(pressed ? d * 2f : 0f)
                .setDuration(90)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled() || switching) return false;
        final float x = event.getX();
        final float y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                cancelSlide();
                dragging = false;
                downX = x;
                downY = y;
                setPressedState(true);
                return true;
            case MotionEvent.ACTION_MOVE: {
                final float dx = x - downX;
                final float dy = y - downY;
                if (!dragging && Math.abs(dx) > dp(10)
                        && Math.abs(dx) > Math.abs(dy)) {
                    dragging = true;
                    setPressedState(false);
                }
                if (dragging) {
                    final float w = getWidth();
                    slideOffset = Math.max(-w * 0.6f,
                            Math.min(w * 0.6f, dx));
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                setPressedState(false);
                if (!dragging) {
                    // A tap: open the drawer (only on UP, and only if the
                    // finger barely moved -- prototype: 22dp).
                    if (event.getActionMasked() == MotionEvent.ACTION_UP
                            && Math.abs(x - downX) < dp(22)
                            && Math.abs(y - downY) < dp(22)
                            && listener != null) {
                        listener.onOpenDrawer();
                    }
                    return true;
                }
                dragging = false;
                // Prototype swipe threshold: 28dp.
                if (Math.abs(slideOffset) > dp(28)) {
                    final int direction = slideOffset < 0 ? 1 : -1;
                    if (fast) {
                        switching = false;
                        slideOffset = 0f;
                        invalidate();
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        if (listener != null) listener.onStepFilm(direction);
                        return true;
                    }
                    switching = true;
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    final float w = getWidth();
                    final float from = slideOffset;
                    final float to = direction > 0 ? -w : w;
                    slideAnimator = ValueAnimator.ofFloat(from, to);
                    slideAnimator.setDuration(130);
                    slideAnimator.setInterpolator(new DecelerateInterpolator());
                    slideAnimator.addUpdateListener(a -> {
                        slideOffset = (Float) a.getAnimatedValue();
                        invalidate();
                    });
                    slideAnimator.addListener(
                            new android.animation.AnimatorListenerAdapter() {
                                @Override
                                public void onAnimationEnd(
                                        android.animation.Animator a) {
                                    if (listener != null) {
                                        listener.onStepFilm(direction);
                                    }
                                    // If the activity never calls animateIn
                                    // (no film to step to), spring back so
                                    // the box does not stay off-screen.
                                    if (switching) springBack();
                                }
                            });
                    slideAnimator.start();
                } else {
                    springBack();
                }
                return true;
            }
            default:
                return false;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        final CameraSkin s = skin;
        if (s == null) return;
        final float w = getWidth();
        final float h = getHeight();
        if (w <= 0 || h <= 0) return;
        final float density = getResources().getDisplayMetrics().density;

        // The window: soft outer shadow + top highlight, no dark slot,
        // no groove outline. The box art fills it.
        final RectF rect = new RectF(0, 0, w, h);
        final float radius = dp(14);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x00000000);
        paint.setShadowLayer(density * (pressedState ? 2f : 6f), 0,
                density * (pressedState ? 1f : 6f),
                pressedState ? s.groove : s.shadowSoftSm);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.clearShadowLayer();
        // Top highlight.
        paint.setColor(0x47FFFFFF);
        final RectF hi = new RectF(rect.left + radius, rect.top,
                rect.right - radius, rect.top + density);
        canvas.drawRoundRect(hi, density * 0.5f, density * 0.5f, paint);

        // The box, inset 1.5dp, sliding with the gesture.
        if (info != null) {
            canvas.save();
            canvas.translate(slideOffset, 0);
            final RectF box = new RectF(dp(1.5f), dp(1.5f),
                    w - dp(1.5f), h - dp(1.5f));
            FilmBoxArt.drawBox(canvas, box, info, density);
            canvas.restore();
        }
    }
}
