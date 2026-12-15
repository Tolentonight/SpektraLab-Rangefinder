package app.spektralab;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup.LayoutParams;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import app.spektralab.engine.FotuFilm;

/**
 * Material You: the film-roll page as a darkroom.
 *
 * <p>The page always uses {@link M3Theme#darkroom()}: dark surfaces,
 * a safelight-red primary and a tungsten-amber tertiary, whatever the
 * system light/dark mode is. MD3 shapes throughout -- 16dp cards,
 * 20dp filled buttons, a segmented engine switch, a linear progress
 * track on the roll in play -- with the film's box art on the status
 * card and the load card.
 *
 * <p>Logic is unchanged from the detail pass: the develop experience
 * lives on its own page, DarkroomActivity ("冲洗室"). This page loads
 * a roll (film + size), shows the roll in play, offers the early cut,
 * and hands off to the darkroom when a roll is ready to develop,
 * developing, or developed. The film card opens the film list for the
 * active engine, and the engine switch changes engines -- the next
 * roll takes the active engine's film.
 */
public class FilmRollActivity extends Activity {

    /** Material You darkroom theme: dark surfaces, safelight-red
     *  primary, tungsten-amber tertiary. The page always uses it,
     *  whatever the system light/dark mode is -- a darkroom keeps
     *  its own light. */
    private M3Theme theme;

    private LinearLayout content;
    private ScrollView rootScroll;
    private LinearLayout statusCard;
    private M3BoxArtView statusBoxArt;
    private TextView statusTitle;
    private TextView statusDetail;
    private LinearLayout progressTrack;
    private View progressFill;
    private View progressRest;
    private LinearLayout loadSection;
    private LinearLayout filmCard;
    private M3BoxArtView filmBoxArt;
    private TextView filmName;
    private TextView filmSub;
    private M3SegmentedView engineSwitch;
    private TextView cutButton;
    private TextView darkroomButton;
    private TextView negativesButton;
    /** The roll the status card is currently showing, resolved on every
     *  refresh -- the id the action buttons (darkroom, negatives) open,
     *  even when viewedRollId is null and the card follows the default. */
    private String currentViewedRollId = null;
    private M3SheetView filmSheet;

    /** Multi-roll: the roll the status card is showing. Null means
     *  "follow the default": the shooting roll, else the newest
     *  developed roll. A tap on the roll shelf sets it; a new roll or
     *  a retired roll clears it back to the default. */
    private String viewedRollId = null;
    private LinearLayout rollListSection;
    private TextView rollListLabel;
    private LinearLayout rollList;

    /** Box art for the active engine's films (engine 1 presets or
     *  Fotufilm stocks), rebuilt on every refresh. */
    private List<FilmBoxArt.FilmInfo> filmInfos;

    /** The Fotufilm catalog, read once per page. */
    private List<FotuFilm.Stock> fotuStocks;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            FilmRollStore.init(this);
        } catch (IOException e) {
            Toast.makeText(this, "胶卷记录读不出来：" + e.getMessage(), Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        fotuStocks = FotuFilm.readCatalog(this);
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    // ------------------------------------------------------------------
    // UI construction (hand-written Views, like the rest of this app).
    // ------------------------------------------------------------------

    private void buildUi() {
        theme = M3Theme.darkroom();
        // Dark status bar with light icons: the app theme is light,
        // so without this the bar would stay light-on-dark.
        getWindow().setStatusBarColor(theme.surface);
        final View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(decor.getSystemUiVisibility()
                & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);

        final ScrollView scroll = new ScrollView(this);
        rootScroll = scroll;
        scroll.setBackgroundColor(theme.surface);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        final int pad = dp(16);
        content.setPadding(pad, pad, pad, pad);
        scroll.addView(content, new LinearLayout.LayoutParams(-1, -2));
        setContentView(scroll);

        // ---- header: back, title, safelight strip ----
        final TextView back = tonalPill("← 返回");
        back.setOnClickListener(v -> finish());
        content.addView(back, new LinearLayout.LayoutParams(-2, -2));

        final TextView title = new TextView(this);
        title.setText("胶卷");
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(theme.onSurface);
        title.setPadding(0, dp(12), 0, 0);
        content.addView(title, new LinearLayout.LayoutParams(-2, -2));

        final TextView subtitle = new TextView(this);
        subtitle.setText("暗房 · 装卷");
        subtitle.setTextSize(14);
        subtitle.setTextColor(theme.onSurfaceVariant);
        subtitle.setPadding(0, dp(2), 0, 0);
        content.addView(subtitle, new LinearLayout.LayoutParams(-2, -2));

        final View strip = new View(this);
        final GradientDrawable stripBg = new GradientDrawable();
        stripBg.setColor(theme.primary);
        stripBg.setCornerRadius(dp(2));
        strip.setBackground(stripBg);
        final LinearLayout.LayoutParams stripLp =
                new LinearLayout.LayoutParams(-1, dp(4));
        stripLp.setMargins(0, dp(12), 0, dp(16));
        content.addView(strip, stripLp);

        // ---- status card: the roll in play (or its absence) ----
        statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setBackground(cardBg(theme.surfaceContainer, dp(16)));
        statusCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        final LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusBoxArt = new M3BoxArtView(this);
        statusRow.addView(statusBoxArt,
                new LinearLayout.LayoutParams(dp(56), dp(72)));
        final LinearLayout statusCol = new LinearLayout(this);
        statusCol.setOrientation(LinearLayout.VERTICAL);
        statusTitle = new TextView(this);
        statusTitle.setTextSize(18);
        statusTitle.setTypeface(Typeface.DEFAULT_BOLD);
        statusTitle.setTextColor(theme.onSurface);
        statusCol.addView(statusTitle,
                new LinearLayout.LayoutParams(-1, -2));
        statusDetail = new TextView(this);
        statusDetail.setTextSize(14);
        statusDetail.setTextColor(theme.onSurfaceVariant);
        statusDetail.setPadding(0, dp(4), 0, 0);
        statusCol.addView(statusDetail,
                new LinearLayout.LayoutParams(-1, -2));
        final LinearLayout.LayoutParams statusColLp =
                new LinearLayout.LayoutParams(0, -2, 1f);
        statusColLp.setMargins(dp(12), 0, 0, 0);
        statusRow.addView(statusCol, statusColLp);
        statusCard.addView(statusRow,
                new LinearLayout.LayoutParams(-1, -2));
        progressTrack = new LinearLayout(this);
        progressTrack.setOrientation(LinearLayout.HORIZONTAL);
        progressTrack.setBackground(cardBg(theme.surfaceContainerHighest, dp(2)));
        progressFill = new View(this);
        progressFill.setBackground(cardBg(theme.primary, dp(2)));
        progressRest = new View(this);
        progressTrack.addView(progressFill,
                new LinearLayout.LayoutParams(0, dp(4), 0f));
        progressTrack.addView(progressRest,
                new LinearLayout.LayoutParams(0, dp(4), 1f));
        final LinearLayout.LayoutParams trackLp =
                new LinearLayout.LayoutParams(-1, dp(4));
        trackLp.setMargins(0, dp(12), 0, 0);
        statusCard.addView(progressTrack, trackLp);
        content.addView(statusCard, new LinearLayout.LayoutParams(-1, -2));

        // ---- roll shelf: up to 5 rolls, tap to view ----
        rollListSection = new LinearLayout(this);
        rollListSection.setOrientation(LinearLayout.VERTICAL);
        rollListLabel = new TextView(this);
        rollListLabel.setText("胶卷架");
        rollListLabel.setTextSize(18);
        rollListLabel.setTypeface(Typeface.DEFAULT_BOLD);
        rollListLabel.setTextColor(theme.onSurface);
        rollListLabel.setPadding(0, dp(20), 0, dp(8));
        rollListSection.addView(rollListLabel,
                new LinearLayout.LayoutParams(-2, -2));
        rollList = new LinearLayout(this);
        rollList.setOrientation(LinearLayout.VERTICAL);
        rollListSection.addView(rollList,
                new LinearLayout.LayoutParams(-1, -2));
        content.addView(rollListSection,
                new LinearLayout.LayoutParams(-1, -2));

        // ---- load a roll ----
        loadSection = new LinearLayout(this);
        loadSection.setOrientation(LinearLayout.VERTICAL);
        final TextView loadLabel = new TextView(this);
        loadLabel.setText("装卷");
        loadLabel.setTextSize(18);
        loadLabel.setTypeface(Typeface.DEFAULT_BOLD);
        loadLabel.setTextColor(theme.onSurface);
        loadLabel.setPadding(0, dp(20), 0, dp(8));
        loadSection.addView(loadLabel, new LinearLayout.LayoutParams(-2, -2));

        filmCard = new LinearLayout(this);
        filmCard.setOrientation(LinearLayout.HORIZONTAL);
        filmCard.setBackground(cardBg(theme.surfaceContainerHigh, dp(16)));
        filmCard.setPadding(dp(12), dp(12), dp(12), dp(12));
        filmCard.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            showFilmSheet();
        });
        filmBoxArt = new M3BoxArtView(this);
        filmCard.addView(filmBoxArt,
                new LinearLayout.LayoutParams(dp(56), dp(72)));
        final LinearLayout filmCol = new LinearLayout(this);
        filmCol.setOrientation(LinearLayout.VERTICAL);
        filmName = new TextView(this);
        filmName.setTextSize(17);
        filmName.setTypeface(Typeface.DEFAULT_BOLD);
        filmName.setTextColor(theme.onSurface);
        filmCol.addView(filmName, new LinearLayout.LayoutParams(-1, -2));
        filmSub = new TextView(this);
        filmSub.setTextSize(13);
        filmSub.setTextColor(theme.onSurfaceVariant);
        filmSub.setPadding(0, dp(4), 0, 0);
        filmCol.addView(filmSub, new LinearLayout.LayoutParams(-1, -2));
        final LinearLayout.LayoutParams filmColLp =
                new LinearLayout.LayoutParams(0, -2, 1f);
        filmColLp.setMargins(dp(12), 0, 0, 0);
        filmCard.addView(filmCol, filmColLp);
        loadSection.addView(filmCard, new LinearLayout.LayoutParams(-1, -2));

        engineSwitch = new M3SegmentedView(this);
        engineSwitch.setTheme(theme);
        engineSwitch.setLabels(new String[]{"SpektraLab", "Fotufilm"});
        engineSwitch.setOnSelectedListener(i -> {
            // The segmented control reports the tapped segment; only
            // switch when it is not already the active engine.
            final int current = FilmRollStore.getEngine(FilmRollActivity.this);
            final int wanted = i == 1
                    ? FilmRollStore.ENGINE_FOTUFILM
                    : FilmRollStore.ENGINE_SPEKTRALAB;
            if (current != wanted) switchEngine();
            else refresh();
        });
        final LinearLayout.LayoutParams engLp =
                new LinearLayout.LayoutParams(-1, dp(40));
        engLp.setMargins(0, dp(12), 0, 0);
        loadSection.addView(engineSwitch, engLp);

        final LinearLayout sizeRow = new LinearLayout(this);
        sizeRow.setOrientation(LinearLayout.HORIZONTAL);
        sizeRow.setPadding(0, dp(12), 0, 0);
        sizeRow.addView(sizeButton("24 张", 24), rowLp(1));
        sizeRow.addView(sizeButton("36 张", 36), rowLp(1));
        sizeRow.addView(sizeButton("3 张 · 测试", FilmRollStore.SIZE_TEST), rowLp(1));
        loadSection.addView(sizeRow, new LinearLayout.LayoutParams(-1, -2));
        final TextView loadNote = new TextView(this);
        loadNote.setText("胶卷在冲洗前都可以换片，冲洗开始后锁定。3 张是测试规格，跑全流程用。胶卷架最多留 5 卷；满了再装卷，会自动让掉最旧的已出片卷（成片已在相册）。");
        loadNote.setTextSize(13);
        loadNote.setTextColor(theme.onSurfaceVariant);
        loadNote.setPadding(0, dp(8), 0, 0);
        loadSection.addView(loadNote, new LinearLayout.LayoutParams(-1, -2));
        content.addView(loadSection, new LinearLayout.LayoutParams(-1, -2));

        // ---- actions ----
        cutButton = actionButton("提前剪片",
                theme.errorContainer, theme.onErrorContainer);
        cutButton.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            confirmCut();
        });
        final LinearLayout.LayoutParams cutLp =
                new LinearLayout.LayoutParams(-1, -2);
        cutLp.setMargins(0, dp(20), 0, 0);
        content.addView(cutButton, cutLp);

        darkroomButton = actionButton("进冲洗室",
                theme.primary, theme.onPrimary);
        darkroomButton.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            // Multi-roll: the darkroom opens the roll the status card is
            // showing, not just "the" active roll.
            final Intent intent = new Intent(this, DarkroomActivity.class);
            if (viewedRollId != null) {
                intent.putExtra(DarkroomActivity.EXTRA_ROLL_ID, viewedRollId);
            }
            startActivity(intent);
        });
        final LinearLayout.LayoutParams darkLp =
                new LinearLayout.LayoutParams(-1, -2);
        darkLp.setMargins(0, dp(12), 0, 0);
        content.addView(darkroomButton, darkLp);

        // Negatives manager: preview a DEVELOPED roll's finished photos,
        // multi-select frames, and delete their latent originals in one
        // batch. Only a developed roll has finished photos to preview and
        // originals that are safe to delete.
        negativesButton = actionButton("管理底片",
                theme.secondaryContainer, theme.onSecondaryContainer);
        negativesButton.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            final Intent intent = new Intent(this, NegativesActivity.class);
            if (currentViewedRollId != null) {
                intent.putExtra(NegativesActivity.EXTRA_ROLL_ID, currentViewedRollId);
            }
            startActivity(intent);
        });
        final LinearLayout.LayoutParams negLp =
                new LinearLayout.LayoutParams(-1, -2);
        negLp.setMargins(0, dp(12), 0, 0);
        content.addView(negativesButton, negLp);

        // The film list sheet (empty until first opened).
        filmSheet = new M3SheetView(this);
        filmSheet.setTheme(theme);
        // App-wide typography: Newsreader for every Latin/digit label.
        AppFonts.applyTo(scroll);
    }

    /** A rounded-corner solid fill, the MD3 card/surface shape used
     *  across this page. */
    private static GradientDrawable cardBg(int color, int radius) {
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(radius);
        return bg;
    }

    /** A tonal pill (back button): surfaceContainer fill, 1dp
     *  outlineVariant stroke, full capsule radius, onSurface text. */
    private TextView tonalPill(String text) {
        final TextView pill = new TextView(this);
        pill.setText(text);
        pill.setTextSize(14);
        pill.setGravity(android.view.Gravity.CENTER);
        pill.setPadding(dp(14), dp(10), dp(14), dp(10));
        pill.setTextColor(theme.onSurface);
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.surfaceContainer);
        bg.setCornerRadius(dp(20));
        bg.setStroke(dp(1), theme.outlineVariant);
        pill.setBackground(bg);
        return pill;
    }

    /** A full-width MD3 filled button: solid fill, 20dp radius,
     *  centred text. */
    private TextView actionButton(String text, int bg, int fg) {
        final TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(17);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(android.view.Gravity.CENTER);
        b.setPadding(0, dp(14), 0, dp(14));
        b.setTextColor(fg);
        b.setBackground(cardBg(bg, dp(20)));
        b.setClickable(true);
        return b;
    }

    private LinearLayout.LayoutParams rowLp(int weight) {
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(0, -2, weight);
        lp.setMargins(dp(2), 0, dp(2), 0);
        return lp;
    }

    private TextView sizeButton(String label, final int size) {
        final TextView b = actionButton(label,
                theme.surfaceContainerHigh, theme.onSurface);
        b.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            try {
                // The next roll takes the active engine's film. The paper
                // is the engine-1 default; the Fotufilm path ignores it
                // (it uses the stock's default medium).
                final String film = FilmRollStore.getActiveFilmPreset(
                        FilmRollActivity.this, fotuFallback());
                final String paper = FilmPresets.byFilm(film).printStock;
                final FilmRollStore.FilmRoll roll = FilmRollStore.createRoll(
                        FilmRollActivity.this, film, paper, size);
                String msg = "已装卷：" + roll.name;
                if (FilmRollStore.lastAutoDroppedRollName != null) {
                    msg += "（已满 5 卷，移除了最旧的已出片卷："
                            + FilmRollStore.lastAutoDroppedRollName
                            + "，成片已在相册）";
                }
                Toast.makeText(FilmRollActivity.this, msg, Toast.LENGTH_LONG).show();
                refresh();
            } catch (Throwable t) {
                Toast.makeText(FilmRollActivity.this, "装卷失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
        return b;
    }

    // ------------------------------------------------------------------
    // Actions.
    // ------------------------------------------------------------------

    /** Pick a film directly from the list (the roll's film until
     *  developing, like the camera page's film button). */
    private void selectFilm(String stock) {
        if (stock == null) return;
        try {
            if (FotuFilm.isFotu(stock)) {
                FilmRollStore.setFotuFilmPreset(this, stock);
            } else {
                FilmRollStore.setFilmPreset(this, stock);
            }
            Toast.makeText(this, "胶片：" + filmDisplayName(stock),
                    Toast.LENGTH_SHORT).show();
            refresh();
        } catch (Throwable t) {
            Toast.makeText(this, "换片失败：" + t.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    /** The film list for the active engine -- a bottom sheet with every
     *  film as a box-art card, so the user picks one instead of tapping
     *  through the whole catalog one by one. */
    private void showFilmSheet() {
        if (filmSheet == null || rootScroll == null) return;
        buildFilmSheetContent();
        filmSheet.show(rootScroll);
    }

    private void buildFilmSheetContent() {
        final ScrollView scroll = new ScrollView(this);
        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(14), dp(18), dp(26));
        scroll.addView(content,
                new ScrollView.LayoutParams(-1, -2));

        final LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
        final TextView title = new TextView(this);
        title.setText("胶片暗盒库");
        title.setTextSize(18);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(theme.onSurface);
        titleCol.addView(title);
        final TextView sub = new TextView(this);
        sub.setText(FilmRollStore.getEngine(this)
                == FilmRollStore.ENGINE_FOTUFILM ? "Fotufilm" : "SpektraLab");
        sub.setTextSize(12);
        sub.setTextColor(theme.onSurfaceVariant);
        titleCol.addView(sub);
        header.addView(titleCol);
        final TextView done = tonalPill("完成");
        done.setOnClickListener(v -> filmSheet.hide());
        header.addView(done);
        final LinearLayout.LayoutParams headerLp =
                new LinearLayout.LayoutParams(-1, -2);
        headerLp.bottomMargin = dp(12);
        content.addView(header, headerLp);

        if (filmInfos == null) {
            filmInfos = FilmRollStore.getEngine(this) == FilmRollStore.ENGINE_FOTUFILM
                    ? FilmBoxArt.stocksToInfos(fotuStocks)
                    : FilmBoxArt.presetsToInfos(FilmPresets.all(this));
        }
        final String activeFilm =
                FilmRollStore.getActiveFilmPreset(this, fotuFallback());
        // A real vertical list: one row per film (thumb + name + ISO
        // + a check on the loaded one). The first build used a
        // two-column box-art grid here and the user rightly asked
        // for a list instead -- a grid you have to scan, a list you
        // can read top to bottom.
        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        for (final FilmBoxArt.FilmInfo info : filmInfos) {
            final boolean selected = info.stockId.equals(activeFilm);
            final LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            final GradientDrawable rowBg = new GradientDrawable();
            rowBg.setColor(selected ? theme.primaryContainer
                    : theme.surfaceContainer);
            rowBg.setCornerRadius(dp(12));
            rowBg.setStroke(dp(1), selected ? theme.primary
                    : theme.outlineVariant);
            row.setBackground(rowBg);
            row.setPadding(dp(10), dp(10), dp(10), dp(10));
            final M3BoxArtView art = new M3BoxArtView(this);
            art.setInfo(info);
            row.addView(art, new LinearLayout.LayoutParams(dp(48), dp(60)));
            final LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            final LinearLayout.LayoutParams colLp =
                    new LinearLayout.LayoutParams(0, -2, 1f);
            colLp.setMargins(dp(12), 0, dp(8), 0);
            final TextView name = new TextView(this);
            name.setText(info.name);
            name.setTextSize(17);
            name.setTypeface(null, Typeface.BOLD);
            name.setTextColor(selected ? theme.onPrimaryContainer
                    : theme.onSurface);
            col.addView(name, new LinearLayout.LayoutParams(-1, -2));
            final TextView iso = new TextView(this);
            iso.setText(info.iso == null ? "" : info.iso);
            iso.setTextSize(13);
            iso.setTextColor(selected ? theme.onPrimaryContainer
                    : theme.onSurfaceVariant);
            iso.setPadding(0, dp(2), 0, 0);
            col.addView(iso, new LinearLayout.LayoutParams(-1, -2));
            row.addView(col, colLp);
            final TextView mark = new TextView(this);
            mark.setText(selected ? "✓ 已装入" : "›");
            mark.setTextSize(selected ? 14 : 20);
            mark.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
            mark.setTextColor(selected ? theme.primary
                    : theme.onSurfaceVariant);
            row.addView(mark, new LinearLayout.LayoutParams(-2, -2));
            row.setOnClickListener(v -> {
                selectFilm(info.stockId);
                filmSheet.hide();
            });
            final LinearLayout.LayoutParams rowLp =
                    new LinearLayout.LayoutParams(-1, -2);
            rowLp.setMargins(0, dp(4), 0, dp(4));
            list.addView(row, rowLp);
        }
        content.addView(list, new LinearLayout.LayoutParams(-1, -2));
        AppFonts.applyTo(scroll);
        filmSheet.setContent(scroll);
    }

    /** Switch the render engine; the next roll takes the other engine's film. */
    private void switchEngine() {
        if (fotuStocks == null || fotuStocks.isEmpty()) {
            Toast.makeText(this, "这台设备没有 Fotufilm 胶片。", Toast.LENGTH_SHORT).show();
            return;
        }
        final int next = FilmRollStore.getEngine(this) == FilmRollStore.ENGINE_FOTUFILM
                ? FilmRollStore.ENGINE_SPEKTRALAB : FilmRollStore.ENGINE_FOTUFILM;
        FilmRollStore.setEngine(this, next);
        refresh();
    }

    private void confirmCut() {
        FilmRollStore.FilmRoll active;
        try {
            active = FilmRollStore.getActiveRoll(this);
        } catch (IOException e) {
            Toast.makeText(this, "读胶卷失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        if (active == null) return;
        final String rollId = active.rollId;
        final int shot = active.currentCount;
        final int left = active.size - shot;
        new AlertDialog.Builder(this)
                .setTitle("提前剪片")
                .setMessage("已拍 " + shot + " 张，剩余 " + left + " 张作废。剪片后本卷进入待冲洗，不能再拍。")
                .setPositiveButton("确认剪片", (dialog, which) -> {
                    try {
                        FilmRollStore.cutRoll(FilmRollActivity.this, rollId);
                        Toast.makeText(FilmRollActivity.this, "已剪片，去冲洗室。", Toast.LENGTH_SHORT).show();
                        refresh();
                    } catch (Throwable t) {
                        Toast.makeText(FilmRollActivity.this, "剪片失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ------------------------------------------------------------------
    // Refresh.
    // ------------------------------------------------------------------

    private void refresh() {
        FilmRollStore.FilmRoll active = null;
        FilmRollStore.FilmRoll viewed = null;
        List<FilmRollStore.FilmRoll> all = null;
        try {
            active = FilmRollStore.getActiveRoll(this);
            all = FilmRollStore.listRolls(this);
            // Multi-roll: the shelf keeps finished rolls. The card shows
            // the tapped roll while it is still there, else the shooting
            // roll, else the newest developed roll.
            if (viewedRollId != null) {
                for (FilmRollStore.FilmRoll r : all) {
                    if (r.rollId.equals(viewedRollId)) {
                        viewed = r;
                        break;
                    }
                }
                if (viewed == null) viewedRollId = null;
            }
            if (viewed == null) {
                viewed = active;
                if (viewed == null) {
                    for (FilmRollStore.FilmRoll r : all) {
                        if (FilmRollStore.STATUS_DEVELOPED.equals(r.status)) {
                            viewed = r;
                            break;
                        }
                    }
                }
            }
        } catch (IOException e) {
            statusBoxArt.setVisibility(View.GONE);
            progressTrack.setVisibility(View.GONE);
            statusTitle.setText("胶卷记录读不出来");
            statusDetail.setText(String.valueOf(e.getMessage()));
            return;
        }

        // A new roll can load while a finished roll waits: only a
        // shooting roll hides the load section.
        boolean shooting = false;
        if (all != null) {
            for (FilmRollStore.FilmRoll r : all) {
                if (FilmRollStore.STATUS_SHOOTING.equals(r.status)) {
                    shooting = true;
                    break;
                }
            }
        }
        loadSection.setVisibility(shooting ? View.GONE : View.VISIBLE);

        // Box art follows the active engine, like the camera page.
        filmInfos = FilmRollStore.getEngine(this) == FilmRollStore.ENGINE_FOTUFILM
                ? FilmBoxArt.stocksToInfos(fotuStocks)
                : FilmBoxArt.presetsToInfos(FilmPresets.all(this));

        refreshRollList(all, viewed);

        if (active == null && viewed == null) {
            statusBoxArt.setVisibility(View.GONE);
            progressTrack.setVisibility(View.GONE);
            statusTitle.setText("没有进行中的胶卷");
            statusDetail.setText("装一卷开始拍。");
        } else if (viewed != null) {
            statusBoxArt.setVisibility(View.VISIBLE);
            statusBoxArt.setInfo(filmInfoFor(viewed.filmStock));
            progressTrack.setVisibility(View.VISIBLE);
            statusTitle.setText(rollHeader(viewed));
            statusDetail.setText("胶片：" + filmDisplayName(viewed.filmStock)
                    + " · 已拍 " + viewed.currentCount + "/" + viewed.size
                    + " · " + statusText(viewed.status));
            final int shot = Math.max(0, viewed.currentCount);
            final int left = Math.max(0, viewed.size - shot);
            progressFill.setLayoutParams(
                    new LinearLayout.LayoutParams(0, dp(4), shot));
            progressRest.setLayoutParams(
                    new LinearLayout.LayoutParams(0, dp(4), left));
        }
        final String activeFilm = active != null ? active.filmStock
                : FilmRollStore.getActiveFilmPreset(this, fotuFallback());
        filmName.setText(filmDisplayName(activeFilm));
        filmSub.setText((FilmRollStore.getEngine(this) == FilmRollStore.ENGINE_FOTUFILM
                ? "Fotufilm" : "SpektraLab") + " · 点按打开胶片列表");
        filmBoxArt.setInfo(filmInfoFor(activeFilm));
        engineSwitch.setSelected(
                FilmRollStore.getEngine(this) == FilmRollStore.ENGINE_FOTUFILM ? 1 : 0);
        engineSwitch.setVisibility(
                fotuStocks == null || fotuStocks.isEmpty() ? View.GONE : View.VISIBLE);

        // The cut acts on the active roll, so it only shows while the
        // card is showing that roll, shooting, with shots on it.
        final boolean viewedShooting = viewed != null
                && FilmRollStore.STATUS_SHOOTING.equals(viewed.status);
        cutButton.setVisibility(viewedShooting && viewed.currentCount > 0
                ? View.VISIBLE : View.GONE);
        // The darkroom opens the viewed roll: a ready/developing roll can
        // develop, a developed roll can be viewed and re-developed.
        final boolean canDarkroom = viewed != null
                && (FilmRollStore.STATUS_READY_TO_DEVELOP.equals(viewed.status)
                || FilmRollStore.STATUS_DEVELOPING.equals(viewed.status)
                || FilmRollStore.STATUS_DEVELOPED.equals(viewed.status));
        darkroomButton.setVisibility(canDarkroom ? View.VISIBLE : View.GONE);
        // The negatives manager opens the viewed roll, but only once it is
        // developed: only then are there finished photos to preview and
        // originals that are safe to delete.
        currentViewedRollId = viewed == null ? null : viewed.rollId;
        negativesButton.setVisibility(viewed != null
                && FilmRollStore.STATUS_DEVELOPED.equals(viewed.status)
                ? View.VISIBLE : View.GONE);
    }

    /** Rebuild the roll shelf: one row per roll, newest first, at most
     *  MAX_ROLLS. A tap views that roll in the status card above. */
    private void refreshRollList(List<FilmRollStore.FilmRoll> all,
            FilmRollStore.FilmRoll viewed) {
        if (rollList == null) return;
        rollList.removeAllViews();
        final int count = all == null ? 0
                : Math.min(all.size(), FilmRollStore.MAX_ROLLS);
        rollListLabel.setText("胶卷架 · " + count + "/"
                + FilmRollStore.MAX_ROLLS + " 卷");
        rollListSection.setVisibility(count == 0 ? View.GONE : View.VISIBLE);
        if (all == null) return;
        for (int i = 0; i < count; i++) {
            final FilmRollStore.FilmRoll r = all.get(i);
            final boolean selected = viewed != null
                    && r.rollId.equals(viewed.rollId);
            final boolean isShooting =
                    FilmRollStore.STATUS_SHOOTING.equals(r.status);
            final LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            final GradientDrawable rowBg = new GradientDrawable();
            rowBg.setColor(selected ? theme.primaryContainer
                    : theme.surfaceContainer);
            rowBg.setCornerRadius(dp(12));
            rowBg.setStroke(dp(1), selected ? theme.primary
                    : theme.outlineVariant);
            row.setBackground(rowBg);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            final M3BoxArtView art = new M3BoxArtView(this);
            art.setInfo(filmInfoFor(r.filmStock));
            row.addView(art, new LinearLayout.LayoutParams(dp(40), dp(52)));
            final LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            final LinearLayout.LayoutParams colLp =
                    new LinearLayout.LayoutParams(0, -2, 1f);
            colLp.setMargins(dp(12), 0, dp(8), 0);
            final TextView name = new TextView(this);
            name.setText(rollHeader(r));
            name.setTextSize(16);
            name.setTypeface(null, Typeface.BOLD);
            name.setTextColor(selected ? theme.onPrimaryContainer
                    : theme.onSurface);
            col.addView(name, new LinearLayout.LayoutParams(-1, -2));
            final TextView detail = new TextView(this);
            String detailText = "已拍 " + r.currentCount + "/" + r.size
                    + " · " + statusText(r.status)
                    + (isShooting ? " · 拍摄中" : "");
            // Negatives manager: show what the roll's originals cost, so
            // the shelf itself answers "what is filling my storage".
            try {
                final long bytes = FilmRollStore.rollOriginalsBytes(this, r.rollId);
                if (bytes > 0) {
                    detailText += " · 底片 " + FilmRollStore.formatSize(bytes);
                }
            } catch (IOException ignored) {
            }
            detail.setText(detailText);
            detail.setTextSize(13);
            detail.setTextColor(selected ? theme.onPrimaryContainer
                    : theme.onSurfaceVariant);
            detail.setPadding(0, dp(2), 0, 0);
            col.addView(detail, new LinearLayout.LayoutParams(-1, -2));
            row.addView(col, colLp);
            final TextView mark = new TextView(this);
            mark.setText(selected ? "✓" : "›");
            mark.setTextSize(selected ? 16 : 20);
            mark.setTextColor(selected ? theme.primary
                    : theme.onSurfaceVariant);
            row.addView(mark, new LinearLayout.LayoutParams(-2, -2));
            row.setOnClickListener(v -> {
                v.performHapticFeedback(
                        android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                viewedRollId = r.rollId;
                refresh();
            });
            final LinearLayout.LayoutParams rowLp =
                    new LinearLayout.LayoutParams(-1, -2);
            rowLp.setMargins(0, dp(4), 0, dp(4));
            rollList.addView(row, rowLp);
        }
    }

    /** The roll's header line, derived from the roll itself -- the stored
     *  name predates the Fotufilm naming fix and can still say Portra 400
     *  for a Fotufilm roll, so never trust it. */
    private String rollHeader(FilmRollStore.FilmRoll roll) {
        return filmDisplayName(roll.filmStock) + " · " + roll.size + "张 · "
                + new SimpleDateFormat("MM-dd", Locale.US)
                        .format(new Date(roll.createdAt));
    }

    /** The film's display name for either engine (the Fotufilm name comes
     *  from the catalog, read once in onCreate; an unknown id falls back
     *  to the id itself). */
    private String filmDisplayName(String stock) {
        if (stock != null && FotuFilm.isFotu(stock)) {
            final String id = FotuFilm.idOf(stock);
            if (fotuStocks != null) {
                for (FotuFilm.Stock s : fotuStocks) {
                    if (s.id.equals(id)) return s.name;
                }
            }
            return id;
        }
        return FilmPresets.byFilm(stock).displayName;
    }

    /** Box art for a film stock id, for either engine -- the same
     *  lookup the camera page uses (list first, Fotufilm stock next,
     *  engine-1 preset last). */
    private FilmBoxArt.FilmInfo filmInfoFor(String stock) {
        if (filmInfos != null) {
            final FilmBoxArt.FilmInfo info = FilmBoxArt.find(filmInfos, stock);
            if (info != null) return info;
        }
        if (stock != null && FotuFilm.isFotu(stock)) {
            final String id = FotuFilm.idOf(stock);
            if (fotuStocks != null) {
                for (FotuFilm.Stock s : fotuStocks) {
                    if (s.id.equals(id)) return FilmBoxArt.fromStock(s);
                }
            }
            return new FilmBoxArt.FilmInfo(stock, "", id, id,
                    FilmBoxArt.isoLine(id, false),
                    FilmBoxArt.SCHEME_GENERIC);
        }
        return FilmBoxArt.fromPreset(FilmPresets.byFilm(stock));
    }

    /** The Fotufilm fallback: the catalog's first stock, or null when the
     *  catalog is empty (no Fotufilm stocks shipped). */
    private String fotuFallback() {
        if (fotuStocks == null || fotuStocks.isEmpty()) return null;
        return FotuFilm.PREFIX + fotuStocks.get(0).id;
    }

    private static String statusText(String status) {
        if (FilmRollStore.STATUS_SHOOTING.equals(status)) return "拍摄中";
        if (FilmRollStore.STATUS_READY_TO_DEVELOP.equals(status)) return "待冲洗";
        if (FilmRollStore.STATUS_DEVELOPING.equals(status)) return "冲洗扫描中";
        if (FilmRollStore.STATUS_DEVELOPED.equals(status)) return "已出片";
        return status;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
