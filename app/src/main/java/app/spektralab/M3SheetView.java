package app.spektralab;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

/**
 * Material 3 modal bottom sheet container for the camera page.
 *
 * <p>Used for both the settings sheet and the film-selection sheet: the
 * activity builds the content and hands it in with {@link #setContent}.
 * Flat Material 3 only -- a scrim, a surfaceContainerHigh sheet with a
 * 28dp top radius and a drag handle. No shadow layer, no gradients.
 *
 * <p>Show/hide are animated (280ms open / 220ms close, decelerating).
 * Dragging the handle downward moves the sheet with the finger; on
 * release it dismisses past 96dp or on a fast downward fling, and
 * springs back otherwise. The sheet is capped at 82% of the parent
 * height. Colours come only from {@link M3Theme}.
 */
public class M3SheetView extends FrameLayout {

    /** Fired once after the hide animation completes and the view is gone. */
    public interface OnDismissListener {
        void onDismissed();
    }

    private M3Theme theme;
    private final View scrim;
    private final LinearLayout sheet;
    private final View handle;
    private final LinearLayout contentHolder;
    private final GradientDrawable sheetBg;
    private final GradientDrawable handleBg;

    private boolean showing;
    private boolean closing;
    private boolean dismissOnScrimTap = true;
    private OnDismissListener dismissListener;
    private AnimatorSet currentAnim;

    private float dragDownY;
    private float dragStartTrans;
    private VelocityTracker velocityTracker;

    public M3SheetView(Context context) {
        super(context);
        theme = M3Theme.load(context);
        // Block touches from reaching the camera page underneath.
        setClickable(true);

        scrim = new View(context);
        scrim.setClickable(true);
        scrim.setOnClickListener(v -> {
            if (dismissOnScrimTap) hide();
        });
        addView(scrim, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        sheet = new LinearLayout(context);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheetBg = new GradientDrawable();
        sheetBg.setColor(theme.surfaceContainerHigh);
        sheetBg.setCornerRadii(new float[]{
                dp(28), dp(28), dp(28), dp(28), 0, 0, 0, 0});
        sheet.setBackground(sheetBg);
        final LayoutParams sheetLp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sheetLp.gravity = Gravity.BOTTOM;
        addView(sheet, sheetLp);

        handle = new View(context);
        handleBg = new GradientDrawable();
        handleBg.setColor(theme.surfaceContainerHighest);
        handleBg.setCornerRadius(dp(2));
        handle.setBackground(handleBg);
        final LinearLayout.LayoutParams handleLp =
                new LinearLayout.LayoutParams((int) dp(32), (int) dp(4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.topMargin = (int) dp(12);
        handleLp.bottomMargin = (int) dp(8);
        sheet.addView(handle, handleLp);
        handle.setOnTouchListener((v, ev) -> onHandleTouch(ev));

        contentHolder = new LinearLayout(context);
        contentHolder.setOrientation(LinearLayout.VERTICAL);
        sheet.addView(contentHolder, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        applyTheme();
    }

    /** Re-tint from a new theme (scrim, sheet, handle). */
    public void setTheme(M3Theme t) {
        if (t == null) return;
        theme = t;
        applyTheme();
    }

    private void applyTheme() {
        scrim.setBackgroundColor(M3Theme.alpha(theme.scrim, 0.32f));
        sheetBg.setColor(theme.surfaceContainerHigh);
        handleBg.setColor(theme.surfaceContainerHighest);
        invalidate();
    }

    /** Replace the sheet content (placed below the drag handle). */
    public void setContent(View content) {
        contentHolder.removeAllViews();
        // Reset the height cap so a new (shorter) content re-measures.
        final ViewGroup.LayoutParams lp = sheet.getLayoutParams();
        if (lp.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        }
        if (content != null) {
            if (content.getParent() instanceof ViewGroup) {
                ((ViewGroup) content.getParent()).removeView(content);
            }
            contentHolder.addView(content, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        requestLayout();
    }

    /** Add to parent (full size) and play the open animation. No-op when
     *  already showing in the same parent. If a hide animation is
     *  running, it is cancelled and the sheet re-opens. */
    public void show(ViewGroup parent) {
        if (parent == null) return;
        if (showing && getParent() == parent && !closing) return;
        cancelCurrentAnim();
        closing = false;
        if (getParent() instanceof ViewGroup && getParent() != parent) {
            ((ViewGroup) getParent()).removeView(this);
        }
        if (getParent() == null) {
            parent.addView(this, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        }
        showing = true;
        // Animate once laid out, so the sheet height is known.
        sheet.post(() -> {
            if (!showing || closing) return;
            final int h = sheet.getHeight();
            if (h <= 0) {
                sheet.setTranslationY(0f);
                scrim.setAlpha(1f);
                return;
            }
            cancelCurrentAnim();
            sheet.setTranslationY(h);
            scrim.setAlpha(0f);
            final AnimatorSet set = new AnimatorSet();
            final ObjectAnimator trans = ObjectAnimator.ofFloat(
                    sheet, "translationY", h, 0f);
            final ObjectAnimator fade = ObjectAnimator.ofFloat(
                    scrim, "alpha", 0f, 1f);
            set.playTogether(trans, fade);
            set.setDuration(280);
            set.setInterpolator(new DecelerateInterpolator());
            currentAnim = set;
            set.start();
        });
    }

    /** Play the close animation, then remove from the parent. No-op when
     *  not showing or already closing. */
    public void hide() {
        if (!showing || closing) return;
        cancelCurrentAnim();
        startCloseAnimation();
    }

    public boolean isShowing() {
        return showing;
    }

    public void setOnDismissListener(OnDismissListener l) {
        dismissListener = l;
    }

    public void setDismissOnScrimTap(boolean dismiss) {
        dismissOnScrimTap = dismiss;
    }

    /** Cap the sheet at 82% of this view's height; shorter content keeps
     *  its natural (wrap) height. */
    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        // Wide windows (foldable/tablet): cap the sheet at 560dp
        // centred instead of stretching edge to edge. Direct field
        // writes, like the height cap below, so no requestLayout
        // loop starts inside measure.
        final int availW = MeasureSpec.getSize(widthMeasureSpec);
        final int wantW = availW > dp(600)
                ? (int) dp(560) : ViewGroup.LayoutParams.MATCH_PARENT;
        final LayoutParams sheetLp = (LayoutParams) sheet.getLayoutParams();
        if (sheetLp.width != wantW) {
            sheetLp.width = wantW;
            sheetLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        final int maxSheetH = (int) (getMeasuredHeight() * 0.82f);
        if (maxSheetH > 0 && sheet.getMeasuredHeight() > maxSheetH) {
            final ViewGroup.LayoutParams lp = sheet.getLayoutParams();
            if (lp.height != maxSheetH) {
                lp.height = maxSheetH;
                super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            }
        }
    }

    private void startCloseAnimation() {
        closing = true;
        final int h = sheet.getHeight();
        final float startTrans = sheet.getTranslationY();
        final float startAlpha = scrim.getAlpha();
        final AnimatorSet set = new AnimatorSet();
        final ObjectAnimator trans = ObjectAnimator.ofFloat(sheet,
                "translationY", startTrans,
                h > 0 ? h : startTrans + dp(200));
        final ObjectAnimator fade = ObjectAnimator.ofFloat(
                scrim, "alpha", startAlpha, 0f);
        set.playTogether(trans, fade);
        set.setDuration(220);
        set.setInterpolator(new DecelerateInterpolator());
        set.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (cancelled) return;
                finishDismiss();
            }
        });
        currentAnim = set;
        set.start();
    }

    private void finishDismiss() {
        closing = false;
        showing = false;
        currentAnim = null;
        if (getParent() instanceof ViewGroup) {
            ((ViewGroup) getParent()).removeView(this);
        }
        // Reset for the next show.
        sheet.setTranslationY(0f);
        scrim.setAlpha(1f);
        if (dismissListener != null) dismissListener.onDismissed();
    }

    private void cancelCurrentAnim() {
        if (currentAnim != null) {
            final AnimatorSet anim = currentAnim;
            currentAnim = null;
            anim.cancel();
        }
    }

    /** Handle drag: down moves the sheet with the finger; release past
     *  96dp or on a fast downward fling dismisses, otherwise it springs
     *  back to the open position. */
    private boolean onHandleTouch(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                cancelCurrentAnim();
                dragDownY = ev.getRawY();
                dragStartTrans = sheet.getTranslationY();
                if (velocityTracker == null) {
                    velocityTracker = VelocityTracker.obtain();
                } else {
                    velocityTracker.clear();
                }
                velocityTracker.addMovement(ev);
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (velocityTracker != null) velocityTracker.addMovement(ev);
                final float dy = ev.getRawY() - dragDownY;
                float nt = dragStartTrans + dy;
                if (nt < 0f) nt = 0f;
                sheet.setTranslationY(nt);
                final int h = sheet.getHeight();
                if (h > 0) {
                    scrim.setAlpha(Math.max(0f, 1f - nt / h));
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                float vy = 0f;
                if (velocityTracker != null) {
                    velocityTracker.addMovement(ev);
                    velocityTracker.computeCurrentVelocity(1000);
                    vy = velocityTracker.getYVelocity();
                    velocityTracker.recycle();
                    velocityTracker = null;
                }
                final float totalDy = sheet.getTranslationY();
                if (ev.getActionMasked() == MotionEvent.ACTION_UP
                        && (totalDy > dp(96) || vy > 1200f)) {
                    hide();
                } else {
                    // Spring back to the open position.
                    final AnimatorSet back = new AnimatorSet();
                    final ObjectAnimator trans = ObjectAnimator.ofFloat(
                            sheet, "translationY", totalDy, 0f);
                    final ObjectAnimator fade = ObjectAnimator.ofFloat(
                            scrim, "alpha", scrim.getAlpha(), 1f);
                    back.playTogether(trans, fade);
                    back.setDuration(200);
                    back.setInterpolator(new DecelerateInterpolator());
                    currentAnim = back;
                    back.start();
                }
                return true;
            }
            default:
                return false;
        }
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
