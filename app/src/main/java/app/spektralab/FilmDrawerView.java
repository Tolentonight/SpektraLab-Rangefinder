package app.spektralab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * Phase 3 (polish): the film drawer -- the second-level film selector,
 * translated from the HTML/CSS prototype (.sheet-backdrop + .sheet-panel
 * + filmBoxGrid).
 *
 * <p>A bottom sheet over a dimmed camera page (backdrop rgba(10,12,18,
 * 0.62), panel slides up 0.28s). The panel is the body colour, 28dp top
 * corners, a 1.5px light hairline on top, padding 14/18/26, max height
 * 82% of the screen. Title "胶片暗盒库（Film Stock）" with a subtitle
 * and a "关闭" pill.
 *
 * <p>Films are a 2-column grid of packaging cards (prototype
 * grid-cols-2, gap 12dp). Each card shows the full box art (brand band,
 * stripe, name, ISO) with the film name and ISO under it. The selected
 * card carries a 2px accent-secondary border and a "已装入" tag; the
 * others a 1px light hairline. Tap a card to pick that film; tap the
 * dim or the close button to dismiss. The grid is rebuilt fresh on
 * every show() -- the list is small (22 engine-1 films, 47 Fotufilm
 * stocks) and the drawer opens rarely.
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
    private TextView subView;
    private TactilePillButton closeButton;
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
        dimView.setBackgroundColor(0x9E0A0C12);
        dimView.setAlpha(0f);
        dimView.setOnClickListener(v -> hide());
        addView(dimView, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        sheet = new LinearLayout(getContext());
        sheet.setOrientation(LinearLayout.VERTICAL);
        final LayoutParams sheetLp = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM);
        addView(sheet, sheetLp);

        // Title row: "胶片暗盒库（Film Stock）" + subtitle + close pill.
        final LinearLayout titleRow = new LinearLayout(getContext());
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding((int) dp(18), (int) dp(14), (int) dp(18),
                (int) dp(4));
        final LinearLayout titleCol = new LinearLayout(getContext());
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
        titleView = new TextView(getContext());
        titleView.setText("胶片暗盒库（Film Stock）");
        titleView.setTextSize(16);
        titleView.setTypeface(null, android.graphics.Typeface.BOLD);
        titleCol.addView(titleView);
        subView = new TextView(getContext());
        subView.setText("点击包装盒装入相机，或在底部胶片窗左右滑动切卷");
        subView.setTextSize(11);
        titleCol.addView(subView);
        titleRow.addView(titleCol);
        closeButton = new TactilePillButton(getContext());
        closeButton.setSkin(skin);
        closeButton.setText("关闭");
        closeButton.setTextSize(12);
        closeButton.setTypeface(null, android.graphics.Typeface.BOLD);
        closeButton.setTextColor(skin.text);
        closeButton.setPadding((int) dp(12), (int) dp(6), (int) dp(12),
                (int) dp(6));
        closeButton.setOnClickListener(v -> hide());
        titleRow.addView(closeButton);
        sheet.addView(titleRow);

        // The grid, in a scroll view (47 Fotufilm stocks do not fit).
        final ScrollView scroll = new ScrollView(getContext());
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        grid = new GridLayout(getContext());
        grid.setColumnCount(2);
        grid.setPadding((int) dp(18), (int) dp(8), (int) dp(18),
                (int) dp(26));
        scroll.addView(grid, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        sheet.addView(scroll);
        applySkin();
    }

    public void setSkin(CameraSkin skin) {
        if (skin != null) this.skin = skin;
        applySkin();
    }

    public void setOnFilmPickListener(OnFilmPickListener listener) {
        this.listener = listener;
    }

    private void applySkin() {
        // Sheet background: body colour, 28dp top corners, 1.5px light
        // hairline on top.
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(skin.body);
        final float r = dp(28);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        bg.setStroke((int) Math.max(1f, dp(1.5f)), skin.border);
        sheet.setBackground(bg);
        titleView.setTextColor(skin.text);
        if (subView != null) subView.setTextColor(skin.textDim);
        if (closeButton != null) {
            closeButton.setSkin(skin);
            closeButton.setTextColor(skin.text);
        }
    }

    public boolean isShowing() {
        return showing;
    }

    /** Show the drawer for one engine's films. */
    public void show(List<FilmBoxArt.FilmInfo> films, String currentStockId,
                     String engineName) {
        applySkin();
        titleView.setText("胶片暗盒库 · " + engineName);
        grid.removeAllViews();
        if (films != null) {
            for (FilmBoxArt.FilmInfo info : films) {
                grid.addView(buildCell(info,
                        info.stockId.equals(currentStockId)));
            }
        }
        showing = true;
        setVisibility(VISIBLE);
        // Cap the sheet at 82% of the screen height (prototype max 82dvh).
        sheet.post(() -> {
            final int maxH = (int) (getHeight() * 0.82f);
            if (sheet.getHeight() > maxH) {
                sheet.getLayoutParams().height = maxH;
                sheet.requestLayout();
            }
        });
        dimView.setAlpha(0f);
        dimView.animate().alpha(1f).setDuration(200).start();
        sheet.post(() -> {
            sheet.setTranslationY(sheet.getHeight());
            sheet.animate().translationY(0f).setDuration(280)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        });
    }

    public void hide() {
        if (!showing) return;
        showing = false;
        dimView.animate().alpha(0f).setDuration(200).start();
        sheet.animate().translationY(sheet.getHeight()).setDuration(200)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> setVisibility(GONE)).start();
    }

    /** A static box view for one drawer cell. */
    private static final class BoxView extends View {
        private FilmBoxArt.FilmInfo info;

        BoxView(Context context) {
            super(context);
        }

        void setFilm(FilmBoxArt.FilmInfo info) {
            this.info = info;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (info == null) return;
            FilmBoxArt.drawBox(canvas,
                    new RectF(0, 0, getWidth(), getHeight()), info,
                    getResources().getDisplayMetrics().density);
        }
    }

    private View buildCell(FilmBoxArt.FilmInfo info, boolean current) {
        final LinearLayout cell = new LinearLayout(getContext());
        cell.setOrientation(LinearLayout.VERTICAL);
        final GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
        lp.width = 0;
        lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        lp.setMargins((int) dp(6), (int) dp(6), (int) dp(6), (int) dp(6));
        cell.setLayoutParams(lp);
        cell.setClickable(true);

        // Card background: 2px accent-secondary when selected, else a
        // 1px light hairline. Radius 16dp.
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(skin.well);
        bg.setCornerRadius(dp(16));
        bg.setStroke(current ? (int) dp(2) : (int) Math.max(1f, dp(1)),
                current ? skin.accentSecondary : skin.border);
        cell.setBackground(bg);
        cell.setPadding((int) dp(10), (int) dp(10), (int) dp(10),
                (int) dp(10));

        // Box art.
        final BoxView box = new BoxView(getContext());
        box.setFilm(info);
        box.setLayoutParams(new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, (int) dp(96)));
        cell.addView(box);

        // Name + "已装入" tag / ISO.
        final TextView name = new TextView(getContext());
        name.setText(info.name + (current ? " · 已装入" : ""));
        name.setTextSize(12);
        name.setTypeface(null, android.graphics.Typeface.BOLD);
        name.setMaxLines(1);
        name.setTextColor(current ? skin.accentSecondary : skin.text);
        name.setPadding(0, (int) dp(8), 0, 0);
        cell.addView(name, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        final TextView iso = new TextView(getContext());
        iso.setText(info.iso == null ? "" : info.iso);
        iso.setTextSize(10);
        iso.setTextColor(skin.textDim);
        iso.setPadding(0, (int) dp(2), 0, 0);
        cell.addView(iso, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        cell.setOnClickListener(v -> {
            if (listener != null) listener.onFilmPicked(info.stockId);
            hide();
        });
        return cell;
    }
}
