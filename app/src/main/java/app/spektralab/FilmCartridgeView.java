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
 * Phase 3: the film cartridge window (bottom deck, right).
 *
 * <p>The current film as a miniature film box (FilmBoxArt), sitting in a
 * cartridge slot in the hardware body. Two gestures, no click-to-cycle:
 *
 * <ul>
 *   <li>Swipe left / right: the box follows the finger, and past a quarter
 *       of the width it slides out; the activity swaps the film, and the
 *       new box slides in from the other side. One light haptic tick per
 *       switch.</li>
 *   <li>Tap: opens the film drawer (the packaging-style second-level
 *       selector).</li>
 * </ul>
 *
 * <p>Mini mode (setMini(true)) draws the box only, with no touch handling
 * -- the drawer cells reuse this view that way.
 */
public class FilmCartridgeView extends View {

    public interface OnFilmActionListener {
        /** Swipe: +1 is the next film, -1 the previous. The activity swaps
         *  the film (setFilm) and then calls animateIn(direction). */
        void onStepFilm(int direction);

        /** Tap: open the film drawer. */
        void onOpenDrawer();
    }

    private CameraSkin skin = CameraSkin.of(CameraSkin.Theme.HAZE,
            CameraSkin.Chassis.CAPSULE);
    private OnFilmActionListener listener;
    private FilmBoxArt.FilmInfo info;
    private boolean mini = false;
    private boolean fast = false;

    /** Slide offset in px: 0 at rest, +/-width while a box exits/enters. */
    private float slideOffset = 0f;
    private ValueAnimator slideAnimator;
    private boolean switching = false;

    private float downX;
    private float downY;
    private boolean dragging = false;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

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

    /** Mini mode: a static box for the drawer grid. No touch, no slide. */
    public void setMini(boolean mini) {
        this.mini = mini;
        setClickable(!mini);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    /** Phase 3: fast capture -- skip the slide animation on the cartridge
     *  window, so a swipe swaps the film at once. */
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

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (mini || !isEnabled() || switching) return false;
        final float x = event.getX();
        final float y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                cancelSlide();
                dragging = false;
                downX = x;
                downY = y;
                return true;
            case MotionEvent.ACTION_MOVE: {
                final float dx = x - downX;
                final float dy = y - downY;
                if (!dragging && Math.abs(dx) > dp(10)
                        && Math.abs(dx) > Math.abs(dy)) {
                    dragging = true;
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
                if (!dragging) {
                    // A tap: open the drawer (only on UP, and only if the
                    // finger barely moved -- a drag that returns is not a tap).
                    if (event.getActionMasked() == MotionEvent.ACTION_UP
                            && Math.abs(x - downX) < dp(10)
                            && Math.abs(y - downY) < dp(10)
                            && listener != null) {
                        listener.onOpenDrawer();
                    }
                    return true;
                }
                dragging = false;
                final float w = getWidth();
                if (Math.abs(slideOffset) > w * 0.25f) {
                    // Past the threshold: slide out, then let the activity
                    // swap the film and slide the new one in. In fast
                    // capture the swap happens at once, no slide.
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
        final int w = getWidth();
        final int h = getHeight();
        if (w <= 0 || h <= 0) return;
        final float density = getResources().getDisplayMetrics().density;

        // The cartridge slot: a dark groove the box sits in.
        rect.set(0, 0, w, h);
        final float radius = dp(8);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(skin.bodyDark);
        canvas.drawRoundRect(rect, radius, radius, paint);
        // Slot inner top shade.
        paint.setColor(0x40000000);
        canvas.drawRoundRect(new RectF(rect.left, rect.top,
                rect.right, rect.top + dp(5)), radius, radius, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));
        paint.setColor(skin.groove);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setStyle(Paint.Style.FILL);

        // The box, inset 3dp inside the slot, sliding with the gesture.
        if (info != null) {
            canvas.save();
            canvas.translate(slideOffset, 0);
            final RectF box = new RectF(dp(3), dp(3), w - dp(3), h - dp(3));
            FilmBoxArt.drawBox(canvas, box, info, density);
            canvas.restore();
        }
    }
}
