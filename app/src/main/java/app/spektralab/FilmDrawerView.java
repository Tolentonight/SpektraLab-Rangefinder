package app.spektralab;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * Phase 3: the film drawer -- the second-level film selector.
 *
 * <p>A bottom sheet that slides up over a dimmed camera page. Every film
 * of the active engine is one cell: a miniature film box
 * (FilmBoxArt, the real packaging colours and stripes) with the film's
 * name under it. Tap a cell to pick that film; tap the dim or the close
 * row to dismiss. The current film's cell is marked with the accent
 * colour.
 *
 * <p>Show/hide use ViewPropertyAnimator (sheet slides, dim fades). The
 * sheet is built fresh on every show() from the list the activity passes
 * -- the list is small (22 engine-1 films, 47 Fotufilm stocks) and the
 * drawer opens rarely, so rebuilding is cheaper than keeping 47 views
 * alive in the hierarchy.
 */
public class FilmDrawerView extends FrameLayout {

    public interface OnFilmPickListener {
        void onFilmPicked(String stockId);
    }

    private CameraSkin skin = CameraSkin.of(CameraSkin.Theme.HAZE,
            CameraSkin.Chassis.CAPSULE);
    private OnFilmPickListener listener;

    private View dimView;
    private LinearLayout sheet;
    private GridLayout grid;
    private TextView titleView;
    private boolean showing = false;

    public FilmDrawerView(Context context) {
        super(context);
        init();
    }

    public FilmDrawerView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private void init() {
        setVisibility(GONE);

        dimView = new View(getContext());
        dimView.setBackgroundColor(0x80000000);
        dimView.setAlpha(0f);
        dimView.setOnClickListener(v -> hide());
        addView(dimView, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        sheet = new LinearLayout(getContext());
        sheet.setOrientation(LinearLayout.VERTICAL);
        final LayoutParams sheetLp = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM);
        sheetLp.height = LayoutParams.WRAP_CONTENT;
        addView(sheet, sheetLp);

        // Title row: "胶片 · <engine>" + a close button.
        final LinearLayout titleRow = new LinearLayout(getContext());
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding((int) dp(16), (int) dp(12), (int) dp(16), (int) dp(8));
        titleView = new TextView(getContext());
        titleView.setTextSize(16);
        titleView.setLayoutParams(new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
        titleRow.addView(titleView);
        final TextView close = new TextView(getContext());
        close.setText("关闭");
        close.setTextSize(14);
        close.setPadding((int) dp(12), (int) dp(6), (int) dp(12), (int) dp(6));
        close.setOnClickListener(v -> hide());
        titleRow.addView(close);
        sheet.addView(titleRow);

        // The grid, in a scroll view (47 Fotufilm stocks do not fit).
        final ScrollView scroll = new ScrollView(getContext());
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, (int) dp(320)));
        grid = new GridLayout(getContext());
        grid.setColumnCount(3);
        grid.setPadding((int) dp(12), 0, (int) dp(12), (int) dp(16));
        scroll.addView(grid, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        sheet.addView(scroll);
    }

    public void setSkin(CameraSkin skin) {
        if (skin != null) this.skin = skin;
        applySkin();
    }

    public void setOnFilmPickListener(OnFilmPickListener listener) {
        this.listener = listener;
    }

    private void applySkin() {
        // Sheet background: panel colour, top corners rounded.
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(skin.panel);
        final float r = dp(skin.cardRadiusDp());
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        bg.setStroke((int) dp(1), skin.groove);
        sheet.setBackground(bg);
        titleView.setTextColor(skin.text);
    }

    public boolean isShowing() {
        return showing;
    }

    /** Show the drawer for one engine's films. */
    public void show(List<FilmBoxArt.FilmInfo> films, String currentStockId,
                     String engineName) {
        applySkin();
        titleView.setText("胶片 · " + engineName);
        grid.removeAllViews();
        if (films != null) {
            for (FilmBoxArt.FilmInfo info : films) {
                grid.addView(buildCell(info, info.stockId.equals(currentStockId)));
            }
        }
        showing = true;
        setVisibility(VISIBLE);
        dimView.setAlpha(0f);
        dimView.animate().alpha(1f).setDuration(180).start();
        // Slide up from below the screen; the sheet's height is known
        // after layout, so post the animation.
        sheet.post(() -> {
            sheet.setTranslationY(sheet.getHeight());
            sheet.animate().translationY(0f).setDuration(240).start();
        });
    }

    public void hide() {
        if (!showing) return;
        showing = false;
        dimView.animate().alpha(0f).setDuration(180).start();
        sheet.animate().translationY(sheet.getHeight()).setDuration(200)
                .withEndAction(() -> setVisibility(GONE)).start();
    }

    private View buildCell(FilmBoxArt.FilmInfo info, boolean current) {
        final LinearLayout cell = new LinearLayout(getContext());
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding((int) dp(4), (int) dp(4), (int) dp(4), (int) dp(4));
        final GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
        lp.width = 0;
        lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        lp.setMargins((int) dp(2), (int) dp(2), (int) dp(2), (int) dp(2));
        cell.setLayoutParams(lp);

        final FilmCartridgeView box = new FilmCartridgeView(getContext());
        box.setMini(true);
        box.setSkin(skin);
        box.setFilm(info);
        box.setLayoutParams(new LinearLayout.LayoutParams(
                (int) dp(88), (int) dp(60)));
        cell.addView(box);

        final TextView name = new TextView(getContext());
        name.setText(info.name);
        name.setTextSize(11);
        name.setGravity(Gravity.CENTER);
        name.setMaxLines(1);
        name.setTextColor(current ? skin.accent : skin.text);
        name.setPadding(0, (int) dp(4), 0, 0);
        cell.addView(name, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // Current film: an accent underline under the name.
        if (current) {
            final View mark = new View(getContext());
            mark.setBackgroundColor(skin.accent);
            final LinearLayout.LayoutParams markLp =
                    new LinearLayout.LayoutParams((int) dp(24), (int) dp(3));
            markLp.topMargin = (int) dp(3);
            cell.addView(mark, markLp);
        }

        cell.setOnClickListener(v -> {
            if (listener != null) listener.onFilmPicked(info.stockId);
            hide();
        });
        return cell;
    }
}
