package app.spektralab;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.List;

/**
 * Phase 2: the film-roll page.
 *
 * <p>Shows the roll in play (film, size, count, status), the frame slots
 * (numbers only while undeveloped -- no thumbnails, no early peeking), the
 * early-cut entry (two-step confirmation), the develop countdown with the
 * real-time / 10x switch, and, once DEVELOPED, the finished frames as
 * thumbnails that open in the system gallery. When no roll is in play it
 * offers "load a roll" (24 / 36 / 3-test) with a film switcher.
 *
 * <p>The page polls the store every 500 ms while visible, so a countdown or
 * scan running in the background service is reflected live. The frame grid
 * is rebuilt only when its signature changes, so polling never resets the
 * scroll position.
 */
public class FilmRollActivity extends Activity {

    private LinearLayout content;
    private TextView rollInfo;
    private TextView countdownText;
    private LinearLayout loadSection;
    private Button filmButton;
    private GridLayout frameGrid;
    private Button cutButton;
    private Button developButton;
    private LinearLayout speedRow;
    private Button realButton;
    private Button fastButton;

    private FilmRollStore.FilmRoll viewedRoll;
    private String lastGridSignature = "";

    private final Handler pollHandler = new Handler(Looper.getMainLooper());
    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            refresh();
            pollHandler.postDelayed(this, 500);
        }
    };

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
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        pollHandler.postDelayed(pollRunnable, 500);
    }

    @Override
    protected void onPause() {
        super.onPause();
        pollHandler.removeCallbacks(pollRunnable);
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

        countdownText = new TextView(this);
        countdownText.setTextSize(14);
        countdownText.setPadding(0, 0, 0, dp(8));
        content.addView(countdownText, new LinearLayout.LayoutParams(-1, -2));

        // ---- load a roll ----
        loadSection = new LinearLayout(this);
        loadSection.setOrientation(LinearLayout.VERTICAL);
        final TextView loadLabel = new TextView(this);
        loadLabel.setText("装卷");
        loadLabel.setTextSize(16);
        loadSection.addView(loadLabel, new LinearLayout.LayoutParams(-2, -2));
        filmButton = new Button(this);
        filmButton.setTextSize(14);
        filmButton.setOnClickListener(v -> {
            try {
                final FilmPresets.Preset next = FilmRollStore.cycleFilmPreset(FilmRollActivity.this);
                Toast.makeText(FilmRollActivity.this, "胶片：" + next.displayName, Toast.LENGTH_SHORT).show();
                refresh();
            } catch (IOException e) {
                Toast.makeText(FilmRollActivity.this, "换片失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
        loadSection.addView(filmButton, new LinearLayout.LayoutParams(-1, -2));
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

        // ---- frame slots ----
        frameGrid = new GridLayout(this);
        frameGrid.setColumnCount(6);
        frameGrid.setPadding(0, dp(8), 0, 0);
        content.addView(frameGrid, new LinearLayout.LayoutParams(-1, -2));

        // ---- actions ----
        cutButton = new Button(this);
        cutButton.setText("提前剪片");
        cutButton.setTextSize(14);
        cutButton.setOnClickListener(v -> confirmCut());
        content.addView(cutButton, new LinearLayout.LayoutParams(-1, -2));

        developButton = new Button(this);
        developButton.setText("开始冲洗扫描");
        developButton.setTextSize(14);
        developButton.setOnClickListener(v -> startDevelop());
        content.addView(developButton, new LinearLayout.LayoutParams(-1, -2));

        speedRow = new LinearLayout(this);
        speedRow.setOrientation(LinearLayout.HORIZONTAL);
        speedRow.setPadding(0, dp(8), 0, 0);
        realButton = new Button(this);
        realButton.setText("真实时间");
        realButton.setTextSize(13);
        realButton.setOnClickListener(v -> setSpeed(false));
        fastButton = new Button(this);
        fastButton.setText("10x 快速");
        fastButton.setTextSize(13);
        fastButton.setOnClickListener(v -> setSpeed(true));
        speedRow.addView(realButton, rowLp(1));
        speedRow.addView(fastButton, rowLp(1));
        content.addView(speedRow, new LinearLayout.LayoutParams(-1, -2));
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
                final FilmPresets.Preset p =
                        FilmPresets.byFilm(FilmRollStore.getFilmPreset(FilmRollActivity.this));
                final FilmRollStore.FilmRoll roll = FilmRollStore.createRoll(
                        FilmRollActivity.this, p.filmStock, p.printStock, size);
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
                        Toast.makeText(FilmRollActivity.this, "已剪片，去冲洗。", Toast.LENGTH_SHORT).show();
                        refresh();
                    } catch (Throwable t) {
                        Toast.makeText(FilmRollActivity.this, "剪片失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void startDevelop() {
        FilmRollStore.FilmRoll active;
        try {
            active = FilmRollStore.getActiveRoll(this);
        } catch (IOException e) {
            Toast.makeText(this, "读胶卷失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        if (active == null) return;
        if ("developing".equals(DevelopService.phase)
                || "scanning".equals(DevelopService.phase)) {
            Toast.makeText(this, "正在冲洗中…", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!FilmRenderService.isBound()) {
            Toast.makeText(this, "渲染引擎正在准备，稍后再试（先打开一次相机）。", Toast.LENGTH_LONG).show();
            return;
        }
        DevelopService.start(this, active.rollId);
        refresh();
    }

    private void setSpeed(boolean fast) {
        FilmRollStore.setDevelopFast(this, fast);
        DevelopService.requestSpeed(this, fast);
        refresh();
    }

    // ------------------------------------------------------------------
    // Refresh (cheap; the grid rebuilds only when its signature changes).
    // ------------------------------------------------------------------

    private void refresh() {
        FilmRollStore.FilmRoll active = null;
        FilmRollStore.FilmRoll viewed = null;
        try {
            active = FilmRollStore.getActiveRoll(this);
            viewed = active;
            if (viewed == null) {
                final List<FilmRollStore.FilmRoll> all = FilmRollStore.listRolls(this);
                for (FilmRollStore.FilmRoll r : all) {
                    if (FilmRollStore.STATUS_DEVELOPED.equals(r.status)) {
                        viewed = r;
                        break;
                    }
                }
            }
        } catch (IOException e) {
            rollInfo.setText("胶卷记录读不出来：" + e.getMessage());
            return;
        }
        viewedRoll = viewed;

        final boolean fast = FilmRollStore.isDevelopFast(this);
        realButton.setText(fast ? "真实时间" : "✓ 真实时间");
        fastButton.setText(fast ? "✓ 10x 快速" : "10x 快速");

        loadSection.setVisibility(active == null ? View.VISIBLE : View.GONE);
        if (active == null && viewed == null) {
            rollInfo.setText("没有进行中的胶卷。装一卷开始拍。");
            countdownText.setText("");
        } else if (viewed != null) {
            final FilmPresets.Preset p = FilmPresets.byFilm(viewed.filmStock);
            rollInfo.setText(viewed.name + "\n胶片：" + p.displayName
                    + " · 已拍 " + viewed.currentCount + "/" + viewed.size
                    + " · " + statusText(viewed.status));
        }
        filmButton.setText("胶片："
                + FilmPresets.byFilm(active != null ? active.filmStock
                : FilmRollStore.getFilmPreset(this)).displayName);

        final boolean shooting = active != null
                && FilmRollStore.STATUS_SHOOTING.equals(active.status);
        cutButton.setVisibility(shooting && active.currentCount > 0 ? View.VISIBLE : View.GONE);
        final boolean canDevelop = active != null
                && (FilmRollStore.STATUS_READY_TO_DEVELOP.equals(active.status)
                || FilmRollStore.STATUS_DEVELOPING.equals(active.status));
        developButton.setVisibility(canDevelop ? View.VISIBLE : View.GONE);
        speedRow.setVisibility(canDevelop ? View.VISIBLE : View.GONE);
        if (active != null && FilmRollStore.STATUS_DEVELOPING.equals(active.status)) {
            developButton.setText("继续冲洗扫描");
        } else {
            developButton.setText("开始冲洗扫描");
        }

        if (active != null && FilmRollStore.STATUS_DEVELOPING.equals(active.status)) {
            if ("developing".equals(DevelopService.phase)) {
                countdownText.setText("冲洗中 · 剩余 " + formatMs(DevelopService.developRemainingMs));
            } else if ("scanning".equals(DevelopService.phase)) {
                countdownText.setText("扫描第 " + (DevelopService.scannedCount + 1)
                        + "/" + DevelopService.totalCount + " 张");
            } else if ("failed".equals(DevelopService.phase)) {
                countdownText.setText("冲洗失败：" + DevelopService.error);
            } else {
                countdownText.setText("冲洗已中断，点“继续冲洗扫描”可恢复。");
            }
        } else if (active != null && FilmRollStore.STATUS_READY_TO_DEVELOP.equals(active.status)) {
            countdownText.setText("本卷待冲洗，点“开始冲洗扫描”。"
                    + (fast ? "当前为 10x 快速模拟（约 1 分钟）。" : "当前为真实时间（约 10 分钟）。"));
        } else if (viewed != null && FilmRollStore.STATUS_DEVELOPED.equals(viewed.status)) {
            countdownText.setText("已出片，点一张照片查看。原片已存入相册。");
        } else {
            countdownText.setText("");
        }

        rebuildGridIfChanged(viewed);
    }

    private static String statusText(String status) {
        if (FilmRollStore.STATUS_SHOOTING.equals(status)) return "拍摄中";
        if (FilmRollStore.STATUS_READY_TO_DEVELOP.equals(status)) return "待冲洗";
        if (FilmRollStore.STATUS_DEVELOPING.equals(status)) return "冲洗扫描中";
        if (FilmRollStore.STATUS_DEVELOPED.equals(status)) return "已出片";
        return status;
    }

    private static String formatMs(long ms) {
        final long s = Math.max(0, ms / 1000);
        return (s / 60) + ":" + String.format(java.util.Locale.US, "%02d", s % 60);
    }

    // ------------------------------------------------------------------
    // Frame grid.
    // ------------------------------------------------------------------

    private void rebuildGridIfChanged(FilmRollStore.FilmRoll roll) {
        final StringBuilder sig = new StringBuilder();
        if (roll != null) {
            sig.append(roll.rollId).append('|').append(roll.status)
                    .append('|').append(roll.currentCount).append('|');
            for (FilmRollStore.ShotFrame f : roll.frames) {
                sig.append(f.finishedUri == null ? '0' : '1');
            }
        }
        final String signature = sig.toString();
        if (signature.equals(lastGridSignature)) return;
        lastGridSignature = signature;
        frameGrid.removeAllViews();
        if (roll == null) return;
        final int screenW = getResources().getDisplayMetrics().widthPixels;
        final int gap = dp(4);
        final int cell = (screenW - dp(32) - gap * 5) / 6;
        for (int i = 0; i < roll.size; i++) {
            final FilmRollStore.ShotFrame frame =
                    i < roll.frames.size() ? roll.frames.get(i) : null;
            final View cellView = buildCell(i, frame, cell);
            final GridLayout.LayoutParams lp = new GridLayout.LayoutParams(
                    GridLayout.spec(i / 6), GridLayout.spec(i % 6));
            lp.width = cell;
            lp.height = cell + dp(18);
            lp.setMargins(gap, gap, gap, gap);
            frameGrid.addView(cellView, lp);
        }
    }

    private View buildCell(int index, FilmRollStore.ShotFrame frame, int cell) {
        final LinearLayout cellView = new LinearLayout(this);
        cellView.setOrientation(LinearLayout.VERTICAL);
        cellView.setGravity(Gravity.CENTER_HORIZONTAL);
        if (frame != null && frame.finishedUri != null) {
            final ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackgroundColor(0xFF222222);
            thumb.setTag(frame.finishedUri);
            cellView.addView(thumb, new LinearLayout.LayoutParams(cell, cell));
            loadThumbnail(thumb, frame.finishedUri);
            final String uri = frame.finishedUri;
            cellView.setOnClickListener(v -> {
                try {
                    final Intent intent = new Intent(Intent.ACTION_VIEW);
                    intent.setDataAndType(Uri.parse(uri), "image/jpeg");
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(intent);
                } catch (Throwable t) {
                    Toast.makeText(FilmRollActivity.this,
                            "打不开这张照片：" + t.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        } else if (frame != null) {
            final TextView box = new TextView(this);
            box.setText(String.valueOf(index + 1));
            box.setTextSize(16);
            box.setTextColor(0xFFFFFFFF);
            box.setGravity(Gravity.CENTER);
            box.setBackgroundColor(0xFF555555);
            cellView.addView(box, new LinearLayout.LayoutParams(cell, cell));
        } else {
            final TextView box = new TextView(this);
            box.setText("·");
            box.setTextSize(16);
            box.setTextColor(0xFF888888);
            box.setGravity(Gravity.CENTER);
            box.setBackgroundColor(0xFF222222);
            cellView.addView(box, new LinearLayout.LayoutParams(cell, cell));
        }
        final TextView label = new TextView(this);
        label.setText("第 " + (index + 1) + " 张");
        label.setTextSize(10);
        label.setGravity(Gravity.CENTER);
        cellView.addView(label, new LinearLayout.LayoutParams(-1, -2));
        return cellView;
    }

    /** Load one album thumbnail on a worker thread (API 29+; older: number only). */
    private void loadThumbnail(final ImageView view, final String uriString) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return;
        new Thread(() -> {
            Bitmap bitmap = null;
            try {
                bitmap = getContentResolver().loadThumbnail(
                        Uri.parse(uriString), new Size(256, 256), null);
            } catch (Throwable ignored) {
            }
            if (bitmap == null) return;
            final Bitmap ready = bitmap;
            runOnUiThread(() -> {
                if (uriString.equals(view.getTag())) {
                    view.setImageBitmap(ready);
                }
            });
        }, "thumb-loader").start();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
