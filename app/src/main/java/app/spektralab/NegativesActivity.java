package app.spektralab;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/**
 * Negatives manager: the cleanup channel for latent originals.
 *
 * <p>The finished photos live in the album, but the originals (DNG at 1x,
 * JPEG when zoomed) live in the app-private roll directory, invisible to
 * the user and with no way to delete them -- until this page. It shows one
 * DEVELOPED roll's frames as finished-photo thumbnails in the darkroom
 * style, lets the user multi-select frames, and deletes the selected
 * originals in one batch from a bottom button. Only frames that already
 * have a finished photo can be selected: an undeveloped frame's original
 * IS the photo, and deleting it would lose it.
 *
 * <p>Rules, enforced here and in FilmRollStore:
 * <ul>
 *   <li>Only a DEVELOPED roll can open this page.</li>
 *   <li>Deleting an original never touches the finished photo in the album.</li>
 *   <li>A frame whose original is cleared can no longer be re-developed,
 *       and a roll with any cleared original cannot be re-developed as a
 *       whole (the darkroom hides the re-develop button, and the store
 *       refuses).</li>
 * </ul>
 */
public class NegativesActivity extends Activity {

    public static final String EXTRA_ROLL_ID = "app.spektralab.extra.ROLL_ID";

    private M3Theme theme;
    private String rollId;
    private FilmRollStore.FilmRoll roll;
    private LinearLayout content;
    private TextView subtitle;
    private TextView summaryLine;
    private GridLayout frameGrid;
    private TextView selectAllPill;
    private TextView deleteButton;
    /** Phase 6 (D2): export the one selected original to the album. */
    private TextView exportButton;
    /** Frame indexes currently selected for deletion. */
    private final Set<Integer> selected = new HashSet<>();
    /** Cell wrappers and check badges, indexed by frame index, for
     *  in-place selection updates without rebuilding the grid. */
    private FrameLayout[] cellFrames;
    private TextView[] cellBadges;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            FilmRollStore.init(this);
        } catch (IOException e) {
            Toast.makeText(this, "胶卷记录读不出来：" + e.getMessage(),
                    Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        final Intent intent = getIntent();
        if (intent != null) rollId = intent.getStringExtra(EXTRA_ROLL_ID);
        if (rollId == null) {
            Toast.makeText(this, "没有指定胶卷。", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        buildUi();
        refresh();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null) {
            final String id = intent.getStringExtra(EXTRA_ROLL_ID);
            if (id != null) rollId = id;
        }
        selected.clear();
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    // ------------------------------------------------------------------
    // UI construction (hand-written Views, darkroom style).
    // ------------------------------------------------------------------

    private void buildUi() {
        theme = M3Theme.darkroom();
        getWindow().setStatusBarColor(theme.surface);
        final View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(decor.getSystemUiVisibility()
                & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);

        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(theme.surface);

        final ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        final int pad = dp(16);
        content.setPadding(pad, pad, pad, pad);
        scroll.addView(content, new LinearLayout.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            final int top = insets.getSystemWindowInsetTop();
            content.setPadding(pad, top + dp(8), pad, pad);
            return insets;
        });

        final TextView back = tonalPill("← 返回");
        back.setOnClickListener(v -> finish());
        content.addView(back, new LinearLayout.LayoutParams(-2, -2));

        final TextView title = new TextView(this);
        title.setText("底片");
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(theme.onSurface);
        title.setPadding(0, dp(12), 0, 0);
        content.addView(title, new LinearLayout.LayoutParams(-2, -2));

        subtitle = new TextView(this);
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

        final LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(cardBg(theme.surfaceContainer, dp(16)));
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        summaryLine = new TextView(this);
        summaryLine.setTextSize(16);
        summaryLine.setTypeface(Typeface.DEFAULT_BOLD);
        summaryLine.setTextColor(theme.onSurface);
        card.addView(summaryLine, new LinearLayout.LayoutParams(-1, -2));
        final TextView note = new TextView(this);
        note.setText("点一张照片选中，再点一张取消。只删底片，相册里的成片不动；删掉的底片不能再重冲。");
        note.setTextSize(13);
        note.setTextColor(theme.onSurfaceVariant);
        note.setPadding(0, dp(6), 0, 0);
        card.addView(note, new LinearLayout.LayoutParams(-1, -2));
        content.addView(card, new LinearLayout.LayoutParams(-1, -2));

        frameGrid = new GridLayout(this);
        frameGrid.setColumnCount(3);
        final LinearLayout.LayoutParams gridLp =
                new LinearLayout.LayoutParams(-1, -2);
        gridLp.setMargins(0, dp(16), 0, dp(16));
        content.addView(frameGrid, gridLp);

        // Bottom bar: fixed, outside the scroll -- select-all on the left,
        // one destructive button on the right that deletes the selection.
        final LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(theme.surfaceContainer);
        bar.setPadding(dp(16), dp(12), dp(16), dp(12));
        selectAllPill = tonalPill("全选");
        selectAllPill.setOnClickListener(v -> toggleSelectAll());
        bar.addView(selectAllPill, new LinearLayout.LayoutParams(-2, -2));
        // Phase 6 (D2): export the one selected original to the system
        // album. One frame at a time here -- the whole roll is exported
        // from the darkroom page.
        exportButton = tonalPill("导出底片");
        exportButton.setOnClickListener(v -> exportSelected());
        final LinearLayout.LayoutParams expLp =
                new LinearLayout.LayoutParams(-2, -2);
        expLp.setMargins(dp(12), 0, 0, 0);
        bar.addView(exportButton, expLp);
        deleteButton = actionButton("删除所选底片",
                theme.errorContainer, theme.onErrorContainer);
        deleteButton.setOnClickListener(v -> confirmDelete());
        final LinearLayout.LayoutParams delLp =
                new LinearLayout.LayoutParams(0, -2, 1f);
        delLp.setMargins(dp(12), 0, 0, 0);
        bar.addView(deleteButton, delLp);
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        setContentView(root);
        AppFonts.applyTo(content);
    }

    // ------------------------------------------------------------------
    // Refresh.
    // ------------------------------------------------------------------

    private void refresh() {
        if (rollId == null) return;
        FilmRollStore.FilmRoll r = null;
        try {
            r = FilmRollStore.getRoll(this, rollId);
        } catch (IOException e) {
            Toast.makeText(this, "胶卷记录读不出来：" + e.getMessage(),
                    Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        if (r == null) {
            Toast.makeText(this, "胶卷不存在。", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (!FilmRollStore.STATUS_DEVELOPED.equals(r.status)) {
            Toast.makeText(this, "这卷还没出片，没有可清理的底片。",
                    Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        roll = r;
        // Drop selections that no longer apply (cleared elsewhere, or the
        // roll changed under us).
        final Set<Integer> keep = new HashSet<>();
        for (Integer i : selected) {
            if (isSelectable(frameAt(i))) keep.add(i);
        }
        selected.clear();
        selected.addAll(keep);
        subtitle.setText(roll.name);
        long totalBytes = 0;
        try {
            totalBytes = FilmRollStore.rollOriginalsBytes(this, rollId);
        } catch (IOException ignored) {
        }
        summaryLine.setText("底片共 " + FilmRollStore.formatSize(totalBytes)
                + " · 已选 " + selected.size() + " 张");
        rebuildGrid();
        refreshBottom();
        AppFonts.applyTo(frameGrid);
    }

    private FilmRollStore.ShotFrame frameAt(int index) {
        if (roll == null || index < 0 || index >= roll.frames.size()) return null;
        return roll.frames.get(index);
    }

    /** Only a frame with a finished photo and a live original can be
     *  selected: an undeveloped frame's original IS the photo. */
    private boolean isSelectable(FilmRollStore.ShotFrame frame) {
        return frame != null && frame.finishedUri != null && !frame.originalCleared;
    }

    private void rebuildGrid() {
        frameGrid.removeAllViews();
        if (roll == null) return;
        final int screenW = getResources().getDisplayMetrics().widthPixels;
        final int gap = dp(4);
        final int cell = (screenW - dp(32) - gap * 2) / 3;
        final int count = roll.frames.size();
        cellFrames = new FrameLayout[count];
        cellBadges = new TextView[count];
        for (int i = 0; i < count; i++) {
            final FilmRollStore.ShotFrame frame = roll.frames.get(i);
            final View cellView = buildCell(i, frame, cell);
            final GridLayout.LayoutParams lp = new GridLayout.LayoutParams(
                    GridLayout.spec(i / 3), GridLayout.spec(i % 3));
            lp.width = cell;
            lp.height = cell + dp(20);
            lp.setMargins(gap, gap, gap, gap);
            frameGrid.addView(cellView, lp);
        }
    }

    private View buildCell(final int index, FilmRollStore.ShotFrame frame, int cell) {
        final LinearLayout cellView = new LinearLayout(this);
        cellView.setOrientation(LinearLayout.VERTICAL);
        cellView.setGravity(Gravity.CENTER_HORIZONTAL);
        final boolean selectable = isSelectable(frame);
        final boolean cleared = frame != null && frame.originalCleared;

        final FrameLayout box = new FrameLayout(this);
        box.setBackground(cellFrameBg(selected.contains(index)));
        box.setPadding(dp(3), dp(3), dp(3), dp(3));
        if (frame != null && frame.finishedUri != null) {
            final ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackgroundColor(theme.surfaceContainerHighest);
            thumb.setTag(frame.finishedUri);
            box.addView(thumb, new FrameLayout.LayoutParams(-1, -1));
            loadThumbnail(thumb, frame.finishedUri);
        } else {
            final TextView number = new TextView(this);
            number.setText(String.valueOf(index + 1));
            number.setTextSize(18);
            number.setTextColor(theme.onSurface);
            number.setGravity(Gravity.CENTER);
            number.setBackgroundColor(theme.surfaceContainerHighest);
            box.addView(number, new FrameLayout.LayoutParams(-1, -1));
        }
        final TextView badge = new TextView(this);
        badge.setText("✓");
        badge.setTextSize(14);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setTextColor(theme.onPrimary);
        badge.setGravity(Gravity.CENTER);
        final GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setShape(GradientDrawable.OVAL);
        badgeBg.setColor(theme.primary);
        badge.setBackground(badgeBg);
        badge.setPadding(dp(5), dp(2), dp(5), dp(2));
        final FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(
                -2, -2, Gravity.TOP | Gravity.END);
        badgeLp.setMargins(0, dp(6), dp(6), 0);
        badge.setVisibility(selected.contains(index) ? View.VISIBLE : View.GONE);
        box.addView(badge, badgeLp);
        cellFrames[index] = box;
        cellBadges[index] = badge;
        cellView.addView(box, new LinearLayout.LayoutParams(cell, cell));

        final TextView label = new TextView(this);
        String labelText = "第 " + (index + 1) + " 张";
        if (cleared) {
            labelText += " · 已清理";
        } else if (frame != null) {
            labelText += " · " + frameSizeText(frame);
        }
        label.setText(labelText);
        label.setTextSize(11);
        label.setTextColor(theme.onSurfaceVariant);
        label.setGravity(Gravity.CENTER);
        cellView.addView(label, new LinearLayout.LayoutParams(-1, -2));

        if (selectable) {
            cellView.setOnClickListener(v -> {
                v.performHapticFeedback(
                        android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                if (selected.contains(index)) selected.remove(index);
                else selected.add(index);
                updateCellSelection(index);
                refreshBottom();
            });
        }
        return cellView;
    }

    private String frameSizeText(FilmRollStore.ShotFrame frame) {
        if (frame.originalPath == null || frame.originalPath.isEmpty()) return "—";
        final File file = new File(frame.originalPath);
        if (!file.exists()) return "—";
        return FilmRollStore.formatSize(file.length());
    }

    private GradientDrawable cellFrameBg(boolean isSelected) {
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.surfaceContainerHighest);
        bg.setCornerRadius(dp(8));
        if (isSelected) bg.setStroke(dp(3), theme.primary);
        return bg;
    }

    private void updateCellSelection(int index) {
        if (cellFrames == null || index < 0 || index >= cellFrames.length) return;
        if (cellFrames[index] == null) return;
        cellFrames[index].setBackground(cellFrameBg(selected.contains(index)));
        if (cellBadges[index] != null) {
            cellBadges[index].setVisibility(
                    selected.contains(index) ? View.VISIBLE : View.GONE);
        }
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

    // ------------------------------------------------------------------
    // Selection + delete.
    // ------------------------------------------------------------------

    private int selectableCount() {
        if (roll == null) return 0;
        int n = 0;
        for (FilmRollStore.ShotFrame f : roll.frames) {
            if (isSelectable(f)) n++;
        }
        return n;
    }

    private void toggleSelectAll() {
        if (roll == null) return;
        final int total = selectableCount();
        if (total == 0) return;
        if (selected.size() >= total) {
            selected.clear();
        } else {
            for (FilmRollStore.ShotFrame f : roll.frames) {
                if (isSelectable(f)) selected.add(f.frameIndex);
            }
        }
        for (int i = 0; i < roll.frames.size(); i++) updateCellSelection(i);
        refreshBottom();
    }

    private void refreshBottom() {
        final int total = selectableCount();
        selectAllPill.setText(selected.size() >= total && total > 0
                ? "取消全选" : "全选");
        deleteButton.setText(selected.isEmpty()
                ? "删除所选底片"
                : "删除所选底片（" + selected.size() + " 张）");
        final boolean enabled = !selected.isEmpty();
        deleteButton.setEnabled(enabled);
        deleteButton.setAlpha(enabled ? 1f : 0.4f);
        // Phase 6 (D2): export needs exactly one frame selected.
        final boolean exportable = selected.size() == 1;
        exportButton.setEnabled(exportable);
        exportButton.setAlpha(exportable ? 1f : 0.4f);
        long totalBytes = 0;
        try {
            totalBytes = FilmRollStore.rollOriginalsBytes(this, rollId);
        } catch (IOException ignored) {
        }
        summaryLine.setText("底片共 " + FilmRollStore.formatSize(totalBytes)
                + " · 已选 " + selected.size() + " 张");
    }

    private long selectedBytes() {
        long total = 0;
        for (Integer i : selected) {
            final FilmRollStore.ShotFrame f = frameAt(i);
            if (f == null || f.originalPath == null || f.originalPath.isEmpty()) continue;
            final File file = new File(f.originalPath);
            if (file.exists()) total += file.length();
        }
        return total;
    }

    /** Phase 6 (D2): export the one selected frame's latent original to
     *  the system album, on a worker thread. The note carries the roll
     *  name, paper, developer temperature and weather snapshot. A frame
     *  deleted mid-export fails with a toast, never silently. */
    private void exportSelected() {
        if (selected.size() != 1) {
            Toast.makeText(this, "选一张底片再导出。", Toast.LENGTH_SHORT).show();
            return;
        }
        final int index = selected.iterator().next();
        final FilmRollStore.ShotFrame frame = frameAt(index);
        if (frame == null || roll == null) return;
        final FilmRollStore.FilmRoll exportRoll = roll;
        Toast.makeText(this, "正在导出底片…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String failure = null;
            android.net.Uri uri = null;
            try {
                uri = NegativeExport.exportFrame(NegativesActivity.this,
                        exportRoll, frame,
                        NegativeExport.buildNote(NegativesActivity.this,
                                exportRoll));
            } catch (Throwable t) {
                failure = t.getMessage();
                android.util.Log.w("NegativesActivity", "export failed: " + t);
            }
            final android.net.Uri result = uri;
            final String error = failure;
            runOnUiThread(() -> {
                if (result != null) {
                    Toast.makeText(NegativesActivity.this,
                            "已导出到相册。", Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(NegativesActivity.this,
                            "导出失败"
                            + (error == null ? "：底片已清理或文件不在了。"
                            : "：" + error + "。"),
                            Toast.LENGTH_LONG).show();
                }
                refresh();
            });
        }, "export-negative").start();
    }

    private void confirmDelete() {
        if (selected.isEmpty()) {
            Toast.makeText(this, "先选要清理的底片。", Toast.LENGTH_SHORT).show();
            return;
        }
        final int count = selected.size();
        final String size = FilmRollStore.formatSize(selectedBytes());
        new AlertDialog.Builder(this)
                .setTitle("删除所选底片？")
                .setMessage("将删除 " + count + " 张底片（约 " + size + "）。"
                        + "\n相册里的成片不受影响；删掉的底片不能再重冲。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (d, w) -> doDelete())
                .show();
    }

    private void doDelete() {
        if (rollId == null || selected.isEmpty()) return;
        final Set<Integer> doomed = new HashSet<>(selected);
        final String doomedRollId = rollId;
        // S-24: clearing originals deletes files and rewrites the store
        // (disk I/O) -- the old code did it on the UI thread, so deleting
        // a multi-frame selection froze the page. Same shape as
        // exportSelected above: work on a worker thread, toast and
        // refresh back on the UI thread.
        deleteButton.setEnabled(false);
        new Thread(() -> {
            FilmRollStore.ClearResult result = null;
            String failure = null;
            try {
                result = FilmRollStore.clearFrameOriginals(
                        NegativesActivity.this, doomedRollId, doomed);
            } catch (Throwable t) {
                failure = t.getMessage();
            }
            final FilmRollStore.ClearResult r = result;
            final String err = failure;
            runOnUiThread(() -> {
                deleteButton.setEnabled(true);
                if (r == null) {
                    Toast.makeText(NegativesActivity.this, "清理失败：" + err,
                            Toast.LENGTH_LONG).show();
                    return;
                }
                selected.removeAll(doomed);
                final String msg = "已清理 " + r.cleared + " 张底片，释放 "
                        + FilmRollStore.formatSize(r.freedBytes)
                        + (r.failed > 0 ? "（" + r.failed + " 张没删掉）" : "");
                Toast.makeText(NegativesActivity.this, msg, Toast.LENGTH_LONG).show();
                refresh();
            });
        }, "negatives-delete").start();
    }

    // ------------------------------------------------------------------
    // Small view helpers (same shapes as the darkroom).
    // ------------------------------------------------------------------

    private TextView tonalPill(String text) {
        final TextView pill = new TextView(this);
        pill.setText(text);
        pill.setTextSize(14);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(14), dp(10), dp(14), dp(10));
        pill.setTextColor(theme.onSurface);
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.surfaceContainer);
        bg.setCornerRadius(dp(20));
        bg.setStroke(dp(1), theme.outlineVariant);
        pill.setBackground(bg);
        return pill;
    }

    /** A full-width MD3 filled button: solid fill, 20dp radius, centred text. */
    private TextView actionButton(String text, int bg, int fg) {
        final TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(17);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(0, dp(14), 0, dp(14));
        b.setTextColor(fg);
        b.setBackground(cardBg(bg, dp(20)));
        b.setClickable(true);
        return b;
    }

    private static GradientDrawable cardBg(int color, int radius) {
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(radius);
        return bg;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
