package app.spektralab;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.List;

import app.spektralab.engine.FotuFilm;

/**
 * Detail pass: the film-roll page, now only a roll manager.
 *
 * <p>The develop experience used to live here; it now has its own page,
 * DarkroomActivity ("冲洗室"). This page loads a roll (film + size),
 * shows the roll in play, offers the early cut, and hands off to the
 * darkroom when a roll is ready to develop, developing, or developed.
 * The film button cycles the active engine's film, and the engine button
 * switches engines (SpektraLab / Fotufilm) -- the next roll takes the
 * active engine's film.
 */
public class FilmRollActivity extends Activity {

    private LinearLayout content;
    private TextView rollInfo;
    private LinearLayout loadSection;
    private Button filmButton;
    private Button engineButton;
    private Button cutButton;
    private Button darkroomButton;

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
        final ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        final int pad = dp(16);
        content.setPadding(pad, pad, pad, pad);
        scroll.addView(content, new LinearLayout.LayoutParams(-1, -2));
        setContentView(scroll);

        final TextView back = new TextView(this);
        back.setText("← 返回");
        back.setTextSize(14);
        back.setPadding(0, 0, 0, dp(8));
        back.setOnClickListener(v -> finish());
        content.addView(back, new LinearLayout.LayoutParams(-2, -2));

        final TextView title = new TextView(this);
        title.setText("胶卷");
        title.setTextSize(20);
        content.addView(title, new LinearLayout.LayoutParams(-2, -2));

        rollInfo = new TextView(this);
        rollInfo.setTextSize(14);
        rollInfo.setPadding(0, dp(8), 0, dp(4));
        content.addView(rollInfo, new LinearLayout.LayoutParams(-1, -2));

        // ---- load a roll ----
        loadSection = new LinearLayout(this);
        loadSection.setOrientation(LinearLayout.VERTICAL);
        final TextView loadLabel = new TextView(this);
        loadLabel.setText("装卷");
        loadLabel.setTextSize(16);
        loadSection.addView(loadLabel, new LinearLayout.LayoutParams(-2, -2));
        filmButton = new Button(this);
        filmButton.setTextSize(14);
        filmButton.setOnClickListener(v -> cycleFilm());
        loadSection.addView(filmButton, new LinearLayout.LayoutParams(-1, -2));
        engineButton = new Button(this);
        engineButton.setTextSize(14);
        engineButton.setOnClickListener(v -> switchEngine());
        loadSection.addView(engineButton, new LinearLayout.LayoutParams(-1, -2));
        final LinearLayout sizeRow = new LinearLayout(this);
        sizeRow.setOrientation(LinearLayout.HORIZONTAL);
        sizeRow.setPadding(0, dp(8), 0, 0);
        sizeRow.addView(sizeButton("24 张", 24), rowLp(1));
        sizeRow.addView(sizeButton("36 张", 36), rowLp(1));
        sizeRow.addView(sizeButton("3 张 · 测试", FilmRollStore.SIZE_TEST), rowLp(1));
        loadSection.addView(sizeRow, new LinearLayout.LayoutParams(-1, -2));
        final TextView loadNote = new TextView(this);
        loadNote.setText("胶卷在冲洗前都可以换片，冲洗开始后锁定。3 张是测试规格，跑全流程用。");
        loadNote.setTextSize(12);
        loadNote.setPadding(0, dp(8), 0, 0);
        loadSection.addView(loadNote, new LinearLayout.LayoutParams(-1, -2));
        content.addView(loadSection, new LinearLayout.LayoutParams(-1, -2));

        // ---- actions ----
        cutButton = new Button(this);
        cutButton.setText("提前剪片");
        cutButton.setTextSize(14);
        cutButton.setOnClickListener(v -> confirmCut());
        content.addView(cutButton, new LinearLayout.LayoutParams(-1, -2));

        darkroomButton = new Button(this);
        darkroomButton.setText("进冲洗室");
        darkroomButton.setTextSize(14);
        darkroomButton.setOnClickListener(v ->
                startActivity(new Intent(this, DarkroomActivity.class)));
        content.addView(darkroomButton, new LinearLayout.LayoutParams(-1, -2));
    }

    private LinearLayout.LayoutParams rowLp(int weight) {
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(0, -2, weight);
        lp.setMargins(dp(2), 0, dp(2), 0);
        return lp;
    }

    private Button sizeButton(String label, final int size) {
        final Button b = new Button(this);
        b.setText(label);
        b.setTextSize(13);
        b.setOnClickListener(v -> {
            try {
                // The next roll takes the active engine's film. The paper
                // is the engine-1 default; the Fotufilm path ignores it
                // (it uses the stock's default medium).
                final String film = FilmRollStore.getActiveFilmPreset(
                        FilmRollActivity.this, fotuFallback());
                final String paper = FilmPresets.byFilm(film).printStock;
                final FilmRollStore.FilmRoll roll = FilmRollStore.createRoll(
                        FilmRollActivity.this, film, paper, size);
                Toast.makeText(FilmRollActivity.this, "已装卷：" + roll.name, Toast.LENGTH_SHORT).show();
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

    /** Cycle the film for the active engine (the roll's film until
     *  developing, like the camera page's film button). */
    private void cycleFilm() {
        try {
            final String name;
            if (FilmRollStore.getEngine(this) == FilmRollStore.ENGINE_FOTUFILM) {
                final String next = FilmRollStore.cycleFotuFilmPreset(
                        this, fotuStocks, fotuFallback());
                name = filmDisplayName(next);
            } else {
                final FilmPresets.Preset next = FilmRollStore.cycleFilmPreset(this);
                name = next.displayName;
            }
            Toast.makeText(this, "胶片：" + name, Toast.LENGTH_SHORT).show();
            refresh();
        } catch (IOException e) {
            Toast.makeText(this, "换片失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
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
        boolean hasDeveloped = false;
        try {
            active = FilmRollStore.getActiveRoll(this);
            viewed = active;
            if (viewed == null) {
                final List<FilmRollStore.FilmRoll> all = FilmRollStore.listRolls(this);
                for (FilmRollStore.FilmRoll r : all) {
                    if (FilmRollStore.STATUS_DEVELOPED.equals(r.status)) {
                        viewed = r;
                        hasDeveloped = true;
                        break;
                    }
                }
            }
        } catch (IOException e) {
            rollInfo.setText("胶卷记录读不出来：" + e.getMessage());
            return;
        }

        loadSection.setVisibility(active == null ? View.VISIBLE : View.GONE);
        if (active == null && viewed == null) {
            rollInfo.setText("没有进行中的胶卷。装一卷开始拍。");
        } else if (viewed != null) {
            rollInfo.setText(viewed.name + "\n胶片：" + filmDisplayName(viewed.filmStock)
                    + " · 已拍 " + viewed.currentCount + "/" + viewed.size
                    + " · " + statusText(viewed.status));
        }
        final String activeFilm = active != null ? active.filmStock
                : FilmRollStore.getActiveFilmPreset(this, fotuFallback());
        filmButton.setText("胶片：" + filmDisplayName(activeFilm));
        engineButton.setText("引擎："
                + (FilmRollStore.getEngine(this) == FilmRollStore.ENGINE_FOTUFILM
                ? "Fotufilm" : "SpektraLab"));
        engineButton.setVisibility(
                fotuStocks == null || fotuStocks.isEmpty() ? View.GONE : View.VISIBLE);

        final boolean shooting = active != null
                && FilmRollStore.STATUS_SHOOTING.equals(active.status);
        cutButton.setVisibility(shooting && active.currentCount > 0 ? View.VISIBLE : View.GONE);
        final boolean canDevelop = active != null
                && (FilmRollStore.STATUS_READY_TO_DEVELOP.equals(active.status)
                || FilmRollStore.STATUS_DEVELOPING.equals(active.status));
        darkroomButton.setVisibility(canDevelop || hasDeveloped ? View.VISIBLE : View.GONE);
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
