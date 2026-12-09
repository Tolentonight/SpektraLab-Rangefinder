package app.spektralab;

import android.content.Context;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

/**
 * The bottom-right deck film chip (Material You): a flat card showing
 * the current film's box art. Swipe left/right to switch film, tap to
 * open the film sheet. Replaces the skeuomorphic FilmCartridgeView.
 *
 * <p>Interaction: a horizontal move past 22dp marks a swipe; on release
 * a swipe past 28dp switches to the next/previous film (listener), a
 * smaller move counts as a tap (listener). While pressed the chip dims
 * slightly; a film switch vibrates once.
 */
public class M3FilmChip extends FrameLayout {

    public interface OnFilmChipListener {
        /** Swipe: direction +1 = next film, -1 = previous film. */
        void onSwipeFilm(int direction);
        /** Tap: open the film sheet. */
        void onTapFilm();
    }

    private final M3BoxArtView artView;
    private OnFilmChipListener listener;
    private float downX;
    private float downY;
    private boolean swiping;

    public M3FilmChip(Context context) {
        super(context);
        artView = new M3BoxArtView(context);
        addView(artView, new LayoutParams(-1, -1));
        setClickable(true);
    }

    public void setInfo(FilmBoxArt.FilmInfo info) {
        artView.setInfo(info);
    }

    public void setOnFilmChipListener(OnFilmChipListener l) {
        listener = l;
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        final float x = e.getX();
        final float y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = x;
                downY = y;
                swiping = false;
                setAlpha(0.72f);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(x - downX) > dp(22)) swiping = true;
                return true;
            case MotionEvent.ACTION_UP: {
                setAlpha(1f);
                final float dx = x - downX;
                if (swiping && Math.abs(dx) > dp(28)) {
                    if (listener != null) {
                        listener.onSwipeFilm(dx < 0 ? 1 : -1);
                    }
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                } else if (Math.abs(dx) < dp(22)
                        && Math.abs(y - downY) < dp(22)) {
                    if (listener != null) listener.onTapFilm();
                    performClick();
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                setAlpha(1f);
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
