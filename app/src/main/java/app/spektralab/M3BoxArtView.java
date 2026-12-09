package app.spektralab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.view.View;

/**
 * A view that paints one film box (FilmBoxArt) to fill its bounds.
 * Flat Material You: the box art itself is flat colour blocks (see
 * FilmBoxArt); this view only sizes it. Used by the deck film chip
 * (M3FilmChip) and by the film sheet cards.
 */
public class M3BoxArtView extends View {

    private FilmBoxArt.FilmInfo info;

    public M3BoxArtView(Context context) {
        super(context);
    }

    public void setInfo(FilmBoxArt.FilmInfo info) {
        this.info = info;
        invalidate();
    }

    public FilmBoxArt.FilmInfo getInfo() {
        return info;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (info == null) return;
        final float density = getResources().getDisplayMetrics().density;
        FilmBoxArt.drawBox(canvas,
                new RectF(0, 0, getWidth(), getHeight()), info, density);
    }
}
