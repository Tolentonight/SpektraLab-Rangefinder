package app.spektralab;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import app.spektralab.engine.FotuFilm;

/**
 * Detail pass: the darkroom, standalone.
 *
 * <p>The develop experience used to live inside the roll page, which made
 * the roll page do two jobs (load a roll / watch it develop). Now the roll
 * page only manages rolls, and this page owns developing: the countdown
 * with the real-time / 10x switch, the serial scan progress, and, once
 * DEVELOPED, the finished frames as thumbnails that open in the system
 * gallery. Undeveloped frames show their number only -- no thumbnails, no
 * early peeking.
 *
 * <p>The page polls the store every 500 ms while visible, so a countdown
 * or scan running in the background service is reflected live. The frame
 * grid is rebuilt only when its signature changes, so polling never resets
 * the scroll position.
 *
 * <p>Phase 4 (weather-develop): the page also owns the darkroom
 * temperature panel (weather line, three-mode switch, heater slider)
 * and the non-destructive re-develop flow: cancel a running develop,
 * send a finished roll back to "待冲洗" for a re-wash, or confirm it.
 * The originals are never deleted by this page.
 */
public class DarkroomActivity extends Activity {

    /** Material You darkroom theme: dark surfaces, safelight-red
     *  primary, tungsten-amber tertiary -- the same darkroom the roll
     *  page uses. This page used to be plain system buttons on the
     *  default background (build #52: "毛坯房"). */
    private M3Theme theme;

    private LinearLayout content;
    private TextView rollInfo;
    private TextView statusDetail;
    /** The develop progress bar and the scrolling stage text beside
     *  it: the countdown text used to live here as "剩余 M:SS". */
    private TextView stageText;
    private TextView stageDesc;
    private TextView progressPct;
    private LinearLayout progressTrack;
    private View progressFill;
    private View progressRest;
    private TextView developButton;
    private M3SegmentedView speedSwitch;
    private GridLayout frameGrid;

    /** Phase 4 (weather-develop): the temperature panel -- weather line,
     *  resolved panel line, mode switch, heater slider row -- and the
     *  cancel / re-develop / confirm buttons. The heater slider is
     *  only shown in heater mode; the 500 ms poll must not move it
     *  while the user's finger is on it (see heaterTracking). */
    private static final int REQUEST_LOCATION = 1001;
    private TextView weatherLine;
    private TextView tempPanelLine;
    private M3SegmentedView modeSegmented;
    private LinearLayout heaterRow;
    private SeekBar heaterSeek;
    private TextView heaterLabel;
    private TextView cancelButton;
    private TextView redevelopButton;
    private TextView confirmButton;
    /** Phase 6 (D3): persistent low-storage strip under the title strip. */
    private TextView storageBanner;
    /** Phase 6 (D1/D2): the DEVELOPED roll's originals row -- size line,
     *  whole-roll export button, cleanup button. */
    private TextView negativesInfo;
    private TextView clearNegativesButton;
    private TextView exportRollButton;
    /** Phase 6 (v1 audit S-20): discard a roll with no frames. */
    private TextView discardEmptyButton;
    private boolean heaterTracking = false;
    private int lastHeaterStep = -1;

    private String lastGridSignature = "";
    /** Multi-roll: the roll this page was opened for (from the roll
     *  shelf). Null means "the roll in play": the developing roll, else
     *  a ready one, else the shooting roll, else the newest developed
     *  roll -- the old behaviour in every single-roll case. */
    public static final String EXTRA_ROLL_ID = "app.spektralab.extra.ROLL_ID";
    private String selectedRollId = null;
    /** The Fotufilm catalog, read once per page (the 500 ms poll must not
     *  re-parse catalog.txt twice a second). */
    private List<FotuFilm.Stock> fotuStocks;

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
        fotuStocks = FotuFilm.readCatalog(this);
        final Intent intent = getIntent();
        if (intent != null) selectedRollId = intent.getStringExtra(EXTRA_ROLL_ID);
        buildUi();
        // Phase 4 (weather-develop): refresh the cached weather in the
        // background. A fresh cache answers at once; any failure falls
        // back silently to the 20 C baseline -- the page never waits.
        WeatherSnapshot.fetchAsync(this, snapshot -> {
            if (!isFinishing() && !isDestroyed()) refresh();
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null) {
            final String rollId = intent.getStringExtra(EXTRA_ROLL_ID);
            if (rollId != null) selectedRollId = rollId;
        }
        refresh();
    }

    @Override
    public void onBackPressed() {
        // S-22: leaving no longer cancels the develop. The system back
        // used to abort a countdown (and roll the roll back to 待冲洗)
        // while the "← 返回" pill just left -- two exits, two meanings.
        // Now both just leave: the service keeps the countdown/scan
        // running in the background, and cancelling is the dedicated
        // "取消" pill's job.
        super.onBackPressed();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        // Phase 4: the location answer for "刷新天气". Granted, fetch
        // again at once; refused, stay on the 20 C fallback and say so.
        if (requestCode != REQUEST_LOCATION) return;
        if (grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            refreshWeather(false);
        } else {
            Toast.makeText(this, "未给定位权限，仍按默认室温 20°C 冲洗。",
                    Toast.LENGTH_SHORT).show();
            refresh();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        pollHandler.postDelayed(pollRunnable, 500);
        // Background retention: if the viewed roll is DEVELOPING but no
        // worker is running (the service was killed while the app was
        // away), resume it at once -- returning to this page must not
        // leave the countdown frozen until the user taps "continue".
        // Phase 6: when another roll's worker is running, the viewed
        // roll waits in the queue instead of being dropped -- the
        // service starts it when its turn comes.
        final FilmRollStore.FilmRoll viewed = viewedRoll();
        if (viewed != null
                && FilmRollStore.STATUS_DEVELOPING.equals(viewed.status)
                && (!viewed.rollId.equals(DevelopService.currentRollId)
                || (!"developing".equals(DevelopService.phase)
                && !"scanning".equals(DevelopService.phase)))) {
            // S-26: do not auto-resume a develop the disk cannot hold.
            // runDevelop would fail fast, but the user is on this page --
            // say so here instead of starting a service that only fails.
            if (!StorageGuard.hasRoomForRoll(this, viewed)) {
                showStorageBlockSheet(viewed);
            } else {
                DevelopService.start(this, viewed.rollId);
            }
        }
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
        theme = M3Theme.darkroom();
        // Dark status bar with light icons, like the roll page; the app
        // theme is light, so without this the bar would stay light-on-dark.
        getWindow().setStatusBarColor(theme.surface);
        final View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(decor.getSystemUiVisibility()
                & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);

        final ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(theme.surface);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        final int pad = dp(16);
        content.setPadding(pad, pad, pad, pad);
        scroll.addView(content, new LinearLayout.LayoutParams(-1, -2));
        setContentView(scroll);
        // Edge-to-edge (targetSdk 36): the window draws behind the
        // status bar, so the column pads itself by the system-bar
        // inset. Without this the back pill lands on the status icons
        // (build #52: it overlapped the clock).
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            final int top = insets.getSystemWindowInsetTop();
            content.setPadding(pad, top + dp(8), pad, pad);
            return insets;
        });

        final TextView back = tonalPill("← 返回");
        back.setOnClickListener(v -> finish());
        content.addView(back, new LinearLayout.LayoutParams(-2, -2));

        final TextView title = new TextView(this);
        title.setText("冲洗室");
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(theme.onSurface);
        title.setPadding(0, dp(12), 0, 0);
        content.addView(title, new LinearLayout.LayoutParams(-2, -2));

        final TextView subtitle = new TextView(this);
        subtitle.setText("暗房 · 冲洗扫描");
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

        // Phase 6 (D3): low-storage strip -- hidden unless free space
        // drops below the banner threshold; refresh() keeps it current.
        storageBanner = new TextView(this);
        storageBanner.setTextSize(13);
        storageBanner.setTextColor(theme.onErrorContainer);
        storageBanner.setBackground(cardBg(theme.errorContainer, dp(12)));
        storageBanner.setPadding(dp(14), dp(10), dp(14), dp(10));
        storageBanner.setVisibility(View.GONE);
        final LinearLayout.LayoutParams bannerLp =
                new LinearLayout.LayoutParams(-1, -2);
        bannerLp.bottomMargin = dp(12);
        content.addView(storageBanner, bannerLp);

        // Status card: the roll in play, its film/progress, and the
        // countdown or scan state as the detail lines.
        final LinearLayout statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setBackground(cardBg(theme.surfaceContainer, dp(16)));
        statusCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        rollInfo = new TextView(this);
        rollInfo.setTextSize(18);
        rollInfo.setTypeface(Typeface.DEFAULT_BOLD);
        rollInfo.setTextColor(theme.onSurface);
        statusCard.addView(rollInfo, new LinearLayout.LayoutParams(-1, -2));
        statusDetail = new TextView(this);
        statusDetail.setTextSize(14);
        statusDetail.setTextColor(theme.onSurfaceVariant);
        statusDetail.setPadding(0, dp(4), 0, 0);
        statusCard.addView(statusDetail,
                new LinearLayout.LayoutParams(-1, -2));
        // Develop progress: a fixed stage line with the percentage
        // at its right, a fixed description line under it, and a
        // progress bar below that. The stage text changes with time
        // -- mixing, developing, stop, fix, wash, dry, then scan --
        // instead of a bare countdown. No marquee: the stage line
        // stays put and only its content changes.
        final LinearLayout stageRow = new LinearLayout(this);
        stageRow.setOrientation(LinearLayout.HORIZONTAL);
        stageRow.setGravity(Gravity.CENTER_VERTICAL);
        stageText = new TextView(this);
        stageText.setTextSize(14);
        stageText.setTextColor(theme.onSurfaceVariant);
        stageText.setSingleLine(true);
        stageText.setPadding(0, dp(8), 0, 0);
        stageRow.addView(stageText,
                new LinearLayout.LayoutParams(0, -2, 1f));
        progressPct = new TextView(this);
        progressPct.setTextSize(14);
        progressPct.setTypeface(Typeface.DEFAULT_BOLD);
        progressPct.setTextColor(theme.onSurface);
        progressPct.setPadding(dp(8), dp(8), 0, 0);
        stageRow.addView(progressPct,
                new LinearLayout.LayoutParams(-2, -2));
        statusCard.addView(stageRow,
                new LinearLayout.LayoutParams(-1, -2));
        stageDesc = new TextView(this);
        stageDesc.setTextSize(13);
        stageDesc.setTextColor(theme.onSurfaceVariant);
        stageDesc.setSingleLine(true);
        stageDesc.setEllipsize(android.text.TextUtils.TruncateAt.END);
        stageDesc.setPadding(0, dp(2), 0, 0);
        stageDesc.setVisibility(View.GONE);
        statusCard.addView(stageDesc,
                new LinearLayout.LayoutParams(-1, -2));
        progressTrack = new LinearLayout(this);
        progressTrack.setOrientation(LinearLayout.HORIZONTAL);
        final GradientDrawable trackBg = new GradientDrawable();
        trackBg.setColor(theme.surfaceContainerHighest);
        trackBg.setCornerRadius(dp(4));
        progressTrack.setBackground(trackBg);
        progressFill = new View(this);
        final GradientDrawable fillBg = new GradientDrawable();
        fillBg.setColor(theme.primary);
        fillBg.setCornerRadius(dp(4));
        progressFill.setBackground(fillBg);
        progressTrack.addView(progressFill,
                new LinearLayout.LayoutParams(0, dp(8), 0));
        progressRest = new View(this);
        progressTrack.addView(progressRest,
                new LinearLayout.LayoutParams(0, dp(8), 1000));
        final LinearLayout.LayoutParams trackLp =
                new LinearLayout.LayoutParams(-1, dp(8));
        trackLp.setMargins(0, dp(8), 0, 0);
        statusCard.addView(progressTrack, trackLp);
        content.addView(statusCard, new LinearLayout.LayoutParams(-1, -2));

        // Phase 4 (weather-develop): the temperature panel. Weather line
        // with a refresh pill, the resolved panel line (air temp, mode,
        // developer temp, develop time, grain factor), the three-mode
        // switch, and the heater slider row (heater mode only).
        final LinearLayout tempCard = new LinearLayout(this);
        tempCard.setOrientation(LinearLayout.VERTICAL);
        tempCard.setBackground(cardBg(theme.surfaceContainer, dp(16)));
        tempCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        final LinearLayout weatherRow = new LinearLayout(this);
        weatherRow.setOrientation(LinearLayout.HORIZONTAL);
        weatherRow.setGravity(Gravity.CENTER_VERTICAL);
        weatherLine = new TextView(this);
        weatherLine.setTextSize(14);
        weatherLine.setTextColor(theme.onSurfaceVariant);
        weatherLine.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        weatherRow.addView(weatherLine);
        final TextView weatherRefresh = tonalPill("刷新天气");
        weatherRefresh.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            refreshWeather(true);
        });
        weatherRow.addView(weatherRefresh);
        tempCard.addView(weatherRow,
                new LinearLayout.LayoutParams(-1, -2));
        tempPanelLine = new TextView(this);
        tempPanelLine.setTextSize(14);
        tempPanelLine.setTypeface(Typeface.DEFAULT_BOLD);
        tempPanelLine.setTextColor(theme.onSurface);
        tempPanelLine.setPadding(0, dp(8), 0, 0);
        tempCard.addView(tempPanelLine,
                new LinearLayout.LayoutParams(-1, -2));
        modeSegmented = new M3SegmentedView(this);
        modeSegmented.setTheme(theme);
        modeSegmented.setLabels(new String[]{"跟随天气", "恒温 20°C", "水浴加热"});
        modeSegmented.setOnSelectedListener(i -> {
            DevelopTemp.setMode(this, i);
            refresh();
        });
        final LinearLayout.LayoutParams modeLp =
                new LinearLayout.LayoutParams(-1, dp(40));
        modeLp.topMargin = dp(12);
        tempCard.addView(modeSegmented, modeLp);
        heaterRow = new LinearLayout(this);
        heaterRow.setOrientation(LinearLayout.VERTICAL);
        heaterLabel = new TextView(this);
        heaterLabel.setTextSize(14);
        heaterLabel.setTextColor(theme.onSurface);
        heaterLabel.setPadding(0, dp(10), 0, 0);
        heaterRow.addView(heaterLabel,
                new LinearLayout.LayoutParams(-1, -2));
        heaterSeek = new SeekBar(this);
        heaterSeek.setMax(Math.round((DevelopTemp.HEATER_MAX_C
                - DevelopTemp.HEATER_MIN_C) / DevelopTemp.HEATER_STEP_C));
        heaterSeek.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
                    @Override
                    public void onProgressChanged(SeekBar seekBar, int progress,
                                                  boolean fromUser) {
                        if (!fromUser) return;
                        // Dragging the slider switches to heater mode at
                        // once: a winter roll can be pushed hot by the
                        // drag itself, without touching the mode switch.
                        final float temp = DevelopTemp.HEATER_MIN_C
                                + progress * DevelopTemp.HEATER_STEP_C;
                        DevelopTemp.setHeaterTempC(DarkroomActivity.this, temp);
                        DevelopTemp.setMode(DarkroomActivity.this,
                                DevelopTemp.MODE_HEATER);
                        heaterLabel.setText(heaterLabelText(temp));
                        tempPanelLine.setText(DevelopTemp.panelLine(
                                DarkroomActivity.this,
                                FilmRollStore.isDevelopFast(
                                        DarkroomActivity.this)));
                        if (modeSegmented != null) {
                            modeSegmented.setSelected(DevelopTemp.MODE_HEATER);
                        }
                        if (progress != lastHeaterStep) {
                            lastHeaterStep = progress;
                            seekBar.performHapticFeedback(
                                    android.view.HapticFeedbackConstants.CLOCK_TICK);
                        }
                    }

                    @Override
                    public void onStartTrackingTouch(SeekBar seekBar) {
                        heaterTracking = true;
                    }

                    @Override
                    public void onStopTrackingTouch(SeekBar seekBar) {
                        heaterTracking = false;
                        refresh();
                    }
                });
        heaterRow.addView(heaterSeek,
                new LinearLayout.LayoutParams(-1, -2));
        final LinearLayout heaterEnds = new LinearLayout(this);
        heaterEnds.setOrientation(LinearLayout.HORIZONTAL);
        final TextView heaterMin = new TextView(this);
        heaterMin.setText("18°C");
        heaterMin.setTextSize(11);
        heaterMin.setTextColor(theme.onSurfaceVariant);
        heaterEnds.addView(heaterMin);
        final TextView heaterSpacer = new TextView(this);
        heaterSpacer.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        heaterEnds.addView(heaterSpacer);
        final TextView heaterMax = new TextView(this);
        heaterMax.setText("32°C · 每格 0.5°C");
        heaterMax.setTextSize(11);
        heaterMax.setTextColor(theme.onSurfaceVariant);
        heaterEnds.addView(heaterMax);
        heaterRow.addView(heaterEnds,
                new LinearLayout.LayoutParams(-1, -2));
        tempCard.addView(heaterRow,
                new LinearLayout.LayoutParams(-1, -2));
        final LinearLayout.LayoutParams tempLp =
                new LinearLayout.LayoutParams(-1, -2);
        tempLp.topMargin = dp(12);
        content.addView(tempCard, tempLp);

        developButton = actionButton("开始冲洗扫描",
                theme.primary, theme.onPrimary);
        developButton.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            showDevelopConfirm();
        });
        final LinearLayout.LayoutParams devLp =
                new LinearLayout.LayoutParams(-1, -2);
        devLp.setMargins(0, dp(20), 0, 0);
        content.addView(developButton, devLp);

        speedSwitch = new M3SegmentedView(this);
        speedSwitch.setTheme(theme);
        speedSwitch.setLabels(new String[]{"真实时间", "10x 快速"});
        speedSwitch.setOnSelectedListener(i -> setSpeed(i == 1));
        final LinearLayout.LayoutParams speedLp =
                new LinearLayout.LayoutParams(-1, dp(40));
        speedLp.setMargins(0, dp(12), 0, 0);
        content.addView(speedSwitch, speedLp);

        // Phase 4 (weather-develop): cancel (while developing), and
        // re-develop / confirm (once DEVELOPED and not yet confirmed).
        // Visibility is refresh()'s job; the buttons start hidden.
        cancelButton = actionButton("取消冲洗",
                theme.surfaceContainerHighest, theme.onSurface);
        cancelButton.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            cancelDevelop();
        });
        final LinearLayout.LayoutParams cancelLp =
                new LinearLayout.LayoutParams(-1, -2);
        cancelLp.setMargins(0, dp(12), 0, 0);
        content.addView(cancelButton, cancelLp);
        redevelopButton = actionButton("重新冲洗",
                theme.surfaceContainerHighest, theme.onSurface);
        redevelopButton.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            redevelop();
        });
        final LinearLayout.LayoutParams redevelopLp =
                new LinearLayout.LayoutParams(-1, -2);
        redevelopLp.setMargins(0, dp(12), 0, 0);
        content.addView(redevelopButton, redevelopLp);
        confirmButton = actionButton("确认出片",
                theme.primary, theme.onPrimary);
        confirmButton.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            confirmDeveloped();
        });
        final LinearLayout.LayoutParams confirmLp =
                new LinearLayout.LayoutParams(-1, -2);
        confirmLp.setMargins(0, dp(12), 0, 0);
        content.addView(confirmButton, confirmLp);

        // Phase 6 (D1/D2): the DEVELOPED roll's originals row -- size
        // line, whole-roll export, cleanup. Visibility is refresh()'s
        // job; everything starts hidden.
        negativesInfo = new TextView(this);
        negativesInfo.setTextSize(13);
        negativesInfo.setTextColor(theme.onSurfaceVariant);
        negativesInfo.setPadding(0, dp(16), 0, 0);
        content.addView(negativesInfo,
                new LinearLayout.LayoutParams(-1, -2));
        exportRollButton = actionButton("导出整卷底片到相册",
                theme.surfaceContainerHighest, theme.onSurface);
        exportRollButton.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            exportWholeRoll();
        });
        final LinearLayout.LayoutParams exportLp =
                new LinearLayout.LayoutParams(-1, -2);
        exportLp.setMargins(0, dp(10), 0, 0);
        content.addView(exportRollButton, exportLp);
        clearNegativesButton = actionButton(
                "清理本卷原始底片缓存（保留已出成片）",
                theme.surfaceContainerHighest, theme.onSurface);
        clearNegativesButton.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            showClearNegativesConfirm();
        });
        final LinearLayout.LayoutParams clearLp =
                new LinearLayout.LayoutParams(-1, -2);
        clearLp.setMargins(0, dp(10), 0, 0);
        content.addView(clearNegativesButton, clearLp);

        // Phase 6 (v1 audit S-20): discard a roll that has no frames.
        // Visibility is refresh()'s job; starts hidden.
        discardEmptyButton = actionButton("丢弃这卷空胶卷",
                theme.surfaceContainerHighest, theme.onSurface);
        discardEmptyButton.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            showDiscardEmptyConfirm();
        });
        final LinearLayout.LayoutParams discardLp =
                new LinearLayout.LayoutParams(-1, -2);
        discardLp.setMargins(0, dp(10), 0, 0);
        content.addView(discardEmptyButton, discardLp);

        frameGrid = new GridLayout(this);
        frameGrid.setColumnCount(6);
        frameGrid.setPadding(0, dp(16), 0, 0);
        content.addView(frameGrid, new LinearLayout.LayoutParams(-1, -2));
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

    /** A full-width MD3 filled button: solid fill, 20dp radius,
     *  centred text. */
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

    // ------------------------------------------------------------------
    // Actions.
    // ------------------------------------------------------------------

    /** Phase 5 (defects): the send-to-develop confirm sheet. A bottom
     *  sheet in the darkroom's own visual language -- the same cards,
     *  pills and filled button as the page behind it -- not the bare
     *  system AlertDialog it started as. The roll summary, the three
     *  defect switches and the shared intensity slider live here as
     *  well as in the camera settings; both edit the same prefs, so a
     *  pick in either place is the pick everywhere. The switches write
     *  prefs at once; confirming only starts the develop run, which
     *  snapshots the settings for the whole roll. */
    private void showDevelopConfirm() {
        final FilmRollStore.FilmRoll viewed = viewedRoll();
        if (viewed == null) return;
        if (!FilmRollStore.STATUS_READY_TO_DEVELOP.equals(viewed.status)
                && !FilmRollStore.STATUS_DEVELOPING.equals(viewed.status)) {
            return;
        }
        if ("developing".equals(DevelopService.phase)
                || "scanning".equals(DevelopService.phase)) {
            Toast.makeText(this, "正在冲洗中…", Toast.LENGTH_SHORT).show();
            return;
        }
        // Phase 6 (D3): no room for one more roll -- say so and refuse
        // to start, instead of dying mid-scan with a full disk.
        if (!StorageGuard.hasRoomForRoll(this, viewed)) {
            showStorageBlockSheet(viewed);
            return;
        }
        final boolean resume = FilmRollStore.STATUS_DEVELOPING.equals(viewed.status);
        final M3SheetView sheet = new M3SheetView(this);
        sheet.setTheme(theme);
        sheet.setDismissOnScrimTap(true);
        final android.widget.ScrollView scroll =
                new android.widget.ScrollView(this);
        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(14), dp(18), dp(26));
        scroll.addView(content,
                new android.widget.ScrollView.LayoutParams(-1, -2));

        // Header: title + roll summary + "取消" pill.
        final LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final TextView title = new TextView(this);
        title.setText(resume ? "继续冲洗" : "送冲确认");
        title.setTextSize(16);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(theme.onSurface);
        titleCol.addView(title);
        final TextView sub = new TextView(this);
        sub.setText(viewed.name + " · " + viewed.frames.size() + " 张");
        sub.setTextSize(11);
        sub.setTextColor(theme.onSurfaceVariant);
        titleCol.addView(sub);
        header.addView(titleCol);
        final TextView cancel = tonalPill("取消");
        cancel.setOnClickListener(v -> sheet.hide());
        header.addView(cancel);
        final LinearLayout.LayoutParams headerLp =
                new LinearLayout.LayoutParams(-1, -2);
        headerLp.bottomMargin = dp(12);
        content.addView(header, headerLp);

        // Defect switches: three darkroom cards, same prefs as the
        // camera settings sheet.
        content.addView(sheetSectionTitle("胶片瑕疵"));
        content.addView(defectRow("随机漏光", "暖红/琥珀光斑，片头片尾更重",
                CameraSettings.isDefectLightLeak(this),
                on -> CameraSettings.setDefectLightLeak(this, on)));
        content.addView(defectRow("胶片划痕", "细微纵向划痕线，低对比度",
                CameraSettings.isDefectScratches(this),
                on -> CameraSettings.setDefectScratches(this, on)));
        content.addView(defectRow("暗房微尘", "极小低透明度暗点/亮点",
                CameraSettings.isDefectDust(this),
                on -> CameraSettings.setDefectDust(this, on)));

        // Intensity: a card with label, slider and 弱/强 ends.
        final LinearLayout intensityCard = new LinearLayout(this);
        intensityCard.setOrientation(LinearLayout.VERTICAL);
        intensityCard.setBackground(
                cardBg(theme.surfaceContainer, dp(16)));
        intensityCard.setPadding(dp(16), dp(12), dp(16), dp(12));
        final TextView intensityLabel = new TextView(this);
        intensityLabel.setTextSize(14);
        intensityLabel.setTextColor(theme.onSurface);
        intensityLabel.setText("瑕疵强度 · "
                + CameraSettings.getDefectIntensity(this) + "%");
        intensityCard.addView(intensityLabel,
                new LinearLayout.LayoutParams(-1, -2));
        final SeekBar intensitySeek = new SeekBar(this);
        intensitySeek.setMax(100);
        intensitySeek.setProgress(CameraSettings.getDefectIntensity(this));
        intensitySeek.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
                    @Override
                    public void onProgressChanged(SeekBar seekBar,
                                                  int progress, boolean fromUser) {
                        if (!fromUser) return;
                        CameraSettings.setDefectIntensity(
                                DarkroomActivity.this, progress);
                        intensityLabel.setText("瑕疵强度 · " + progress + "%");
                    }

                    @Override
                    public void onStartTrackingTouch(SeekBar seekBar) {
                    }

                    @Override
                    public void onStopTrackingTouch(SeekBar seekBar) {
                    }
                });
        intensityCard.addView(intensitySeek,
                new LinearLayout.LayoutParams(-1, -2));
        final LinearLayout intensityEnds = new LinearLayout(this);
        intensityEnds.setOrientation(LinearLayout.HORIZONTAL);
        final TextView weakEnd = new TextView(this);
        weakEnd.setText("弱");
        weakEnd.setTextSize(11);
        weakEnd.setTextColor(theme.onSurfaceVariant);
        weakEnd.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        intensityEnds.addView(weakEnd);
        final TextView strongEnd = new TextView(this);
        strongEnd.setText("强");
        strongEnd.setTextSize(11);
        strongEnd.setTextColor(theme.onSurfaceVariant);
        intensityEnds.addView(strongEnd);
        intensityCard.addView(intensityEnds,
                new LinearLayout.LayoutParams(-1, -2));
        final LinearLayout.LayoutParams intensityLp =
                new LinearLayout.LayoutParams(-1, -2);
        intensityLp.bottomMargin = dp(8);
        content.addView(intensityCard, intensityLp);

        // Note line, then the filled confirm button.
        final TextView note = new TextView(this);
        note.setText("瑕疵按每张底片的种子确定，同一张重冲图案不变；"
                + "已扫过的帧不再重扫。");
        note.setTextSize(11);
        note.setTextColor(theme.onSurfaceVariant);
        final LinearLayout.LayoutParams noteLp =
                new LinearLayout.LayoutParams(-1, -2);
        noteLp.topMargin = dp(4);
        noteLp.bottomMargin = dp(16);
        content.addView(note, noteLp);
        final TextView confirm = actionButton(
                resume ? "继续冲洗" : "开始冲洗",
                theme.primary, theme.onPrimary);
        confirm.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            // S-23: disable synchronously -- a double-tap used to call
            // startDevelop twice (the service dedups it, but the sheet
            // and the second start still ran).
            confirm.setEnabled(false);
            sheet.hide();
            startDevelop();
        });
        content.addView(confirm,
                new LinearLayout.LayoutParams(-1, -2));

        sheet.setContent(scroll);
        sheet.show((android.view.ViewGroup) getWindow().getDecorView());
    }

    /** Phase 6 (D3): the storage-block sheet -- how much room is left,
     *  how much this roll needs, and what to do about it. Same darkroom
     *  sheet shape as the develop confirm. */
    private void showStorageBlockSheet(FilmRollStore.FilmRoll viewed) {
        final long free = Math.max(0, StorageGuard.availableBytes(this));
        final long need = StorageGuard.estimateRollBytes(viewed);
        final M3SheetView sheet = new M3SheetView(this);
        sheet.setTheme(theme);
        sheet.setDismissOnScrimTap(true);
        final android.widget.ScrollView scroll =
                new android.widget.ScrollView(this);
        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(14), dp(18), dp(26));
        scroll.addView(content,
                new android.widget.ScrollView.LayoutParams(-1, -2));

        final LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = new TextView(this);
        title.setText("存储空间不足");
        title.setTextSize(16);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(theme.onSurface);
        title.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(title);
        final TextView cancel = tonalPill("知道了");
        cancel.setOnClickListener(v -> sheet.hide());
        header.addView(cancel);
        final LinearLayout.LayoutParams headerLp =
                new LinearLayout.LayoutParams(-1, -2);
        headerLp.bottomMargin = dp(12);
        content.addView(header, headerLp);

        final TextView body = new TextView(this);
        body.setText("剩余 " + FilmRollStore.formatSize(free)
                + "，冲洗本卷约需 " + FilmRollStore.formatSize(need)
                + "。请先导出底片或清理照片，再回来冲洗。");
        body.setTextSize(14);
        body.setTextColor(theme.onSurfaceVariant);
        body.setLineSpacing(0, 1.35f);
        content.addView(body, new LinearLayout.LayoutParams(-1, -2));

        sheet.setContent(scroll);
        sheet.show((android.view.ViewGroup) getWindow().getDecorView());
    }

    /** Phase 6 (D1): the cleanup confirm sheet -- how many originals,
     *  how much space, finished photos untouched, no re-develop
     *  afterwards. Same darkroom sheet shape as the develop confirm. */
    private void showClearNegativesConfirm() {
        final FilmRollStore.FilmRoll viewed = viewedRoll();
        if (viewed == null
                || !FilmRollStore.STATUS_DEVELOPED.equals(viewed.status)) {
            return;
        }
        int count = 0;
        long bytes = 0;
        for (FilmRollStore.ShotFrame f : viewed.frames) {
            if (f.originalCleared || f.originalPath == null
                    || f.originalPath.isEmpty()) {
                continue;
            }
            // Count every uncleared frame, even one whose file is
            // already gone -- clearFrameOriginals counts that as
            // cleared too, so the sheet and the result toast agree.
            count++;
            final java.io.File file = new java.io.File(f.originalPath);
            if (file.isFile()) {
                bytes += file.length();
            }
        }
        if (count == 0) {
            Toast.makeText(this, "本卷原始底片已清理。",
                    Toast.LENGTH_SHORT).show();
            refresh();
            return;
        }
        final int deleteCount = count;
        final long deleteBytes = bytes;
        final String rollId = viewed.rollId;
        final M3SheetView sheet = new M3SheetView(this);
        sheet.setTheme(theme);
        sheet.setDismissOnScrimTap(true);
        final android.widget.ScrollView scroll =
                new android.widget.ScrollView(this);
        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(14), dp(18), dp(26));
        scroll.addView(content,
                new android.widget.ScrollView.LayoutParams(-1, -2));

        final LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final TextView title = new TextView(this);
        title.setText("清理原始底片");
        title.setTextSize(16);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(theme.onSurface);
        titleCol.addView(title);
        final TextView sub = new TextView(this);
        sub.setText(viewed.name + " · " + deleteCount + " 张");
        sub.setTextSize(11);
        sub.setTextColor(theme.onSurfaceVariant);
        titleCol.addView(sub);
        header.addView(titleCol);
        final TextView cancel = tonalPill("取消");
        cancel.setOnClickListener(v -> sheet.hide());
        header.addView(cancel);
        final LinearLayout.LayoutParams headerLp =
                new LinearLayout.LayoutParams(-1, -2);
        headerLp.bottomMargin = dp(12);
        content.addView(header, headerLp);

        final TextView body = new TextView(this);
        body.setText("将删除 " + deleteCount + " 张原始底片（"
                + FilmRollStore.formatSize(deleteBytes)
                + "）。成片已在相册，不受影响；删除后本卷不可重冲。");
        body.setTextSize(14);
        body.setTextColor(theme.onSurfaceVariant);
        body.setLineSpacing(0, 1.35f);
        final LinearLayout.LayoutParams bodyLp =
                new LinearLayout.LayoutParams(-1, -2);
        bodyLp.bottomMargin = dp(16);
        content.addView(body, bodyLp);

        final TextView confirm = actionButton("确认清理",
                theme.primary, theme.onPrimary);
        confirm.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            sheet.hide();
            clearNegatives(rollId);
        });
        content.addView(confirm,
                new LinearLayout.LayoutParams(-1, -2));

        sheet.setContent(scroll);
        sheet.show((android.view.ViewGroup) getWindow().getDecorView());
    }

    /** Phase 6 (D1): delete the roll's latent originals on a worker
     *  thread (file deletes + the atomic store save must never run on
     *  the UI thread). Only the private originals go -- finishedUri /
     *  album photos are never touched. A failed delete is logged and
     *  counted, never silently skipped. */
    private void clearNegatives(final String rollId) {
        new Thread(() -> {
            FilmRollStore.ClearResult outcome = null;
            String failure = null;
            try {
                FilmRollStore.init(DarkroomActivity.this);
                final FilmRollStore.FilmRoll roll =
                        FilmRollStore.getRoll(DarkroomActivity.this, rollId);
                final java.util.Set<Integer> frames = new java.util.HashSet<>();
                if (roll != null) {
                    for (FilmRollStore.ShotFrame f : roll.frames) {
                        if (!f.originalCleared) frames.add(f.frameIndex);
                    }
                }
                outcome = FilmRollStore.clearFrameOriginals(
                        DarkroomActivity.this, rollId, frames);
            } catch (Throwable t) {
                failure = t.getMessage();
                android.util.Log.w("DarkroomActivity",
                        "clear negatives failed: " + t);
            }
            final FilmRollStore.ClearResult result = outcome;
            final String error = failure;
            runOnUiThread(() -> {
                if (result == null) {
                    Toast.makeText(DarkroomActivity.this,
                            "清理失败" + (error == null ? "" : "：" + error)
                            + "，请重试。", Toast.LENGTH_LONG).show();
                } else if (result.failed > 0) {
                    Toast.makeText(DarkroomActivity.this,
                            "已清理 " + result.cleared + " 张，"
                            + result.failed + " 张删不掉（"
                            + FilmRollStore.formatSize(result.freedBytes)
                            + " 已释放）。", Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(DarkroomActivity.this,
                            "已清理 " + result.cleared + " 张原始底片，释放 "
                            + FilmRollStore.formatSize(result.freedBytes)
                            + "。成片不受影响。", Toast.LENGTH_LONG).show();
                }
                refresh();
            });
        }, "clear-negatives").start();
    }

    /** Phase 6 (D2): export the whole roll's latent originals to the
     *  system album, on a worker thread. Cleared frames are skipped;
     *  the toast reports exported / skipped / failed counts. */
    private void exportWholeRoll() {
        final FilmRollStore.FilmRoll viewed = viewedRoll();
        if (viewed == null
                || !FilmRollStore.STATUS_DEVELOPED.equals(viewed.status)) {
            return;
        }
        final String rollId = viewed.rollId;
        Toast.makeText(this, "正在导出底片…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            NegativeExport.Result outcome = null;
            String failure = null;
            try {
                FilmRollStore.init(DarkroomActivity.this);
                final FilmRollStore.FilmRoll roll =
                        FilmRollStore.getRoll(DarkroomActivity.this, rollId);
                if (roll != null) {
                    outcome = NegativeExport.exportRoll(
                            DarkroomActivity.this, roll);
                }
            } catch (Throwable t) {
                failure = t.getMessage();
                android.util.Log.w("DarkroomActivity",
                        "export roll failed: " + t);
            }
            final NegativeExport.Result result = outcome;
            final String error = failure;
            runOnUiThread(() -> {
                if (result == null && error == null) {
                    Toast.makeText(DarkroomActivity.this,
                            "胶卷找不到了。", Toast.LENGTH_SHORT).show();
                } else if (result == null) {
                    Toast.makeText(DarkroomActivity.this,
                            "导出失败：" + error + "，请重试。",
                            Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(DarkroomActivity.this,
                            "已导出 " + result.exported + " 张底片到相册"
                            + (result.skipped > 0
                            ? "（跳过 " + result.skipped + " 张已清理）" : "")
                            + (result.failed > 0
                            ? "，" + result.failed + " 张失败" : "")
                            + "。", Toast.LENGTH_LONG).show();
                }
                refresh();
            });
        }, "export-roll").start();
    }
    private TextView sheetSectionTitle(String text) {
        final TextView title = new TextView(this);
        title.setText(text);
        title.setTextSize(13);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(theme.onSurfaceVariant);
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(16);
        lp.bottomMargin = dp(8);
        title.setLayoutParams(lp);
        return title;
    }

    /** One defect switch row for the develop-confirm sheet: a
     *  darkroom card (surfaceContainer, 16dp radius) with the label
     *  on the left and the M3 switch on the right. */
    private LinearLayout defectRow(String title, String desc, boolean checked,
                                   M3SwitchView.OnCheckedChangeListener listener) {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(cardBg(theme.surfaceContainer, dp(16)));
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        final LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextSize(14);
        titleView.setTextColor(theme.onSurface);
        textCol.addView(titleView);
        final TextView descView = new TextView(this);
        descView.setText(desc);
        descView.setTextSize(11);
        descView.setTextColor(theme.onSurfaceVariant);
        textCol.addView(descView);
        row.addView(textCol);
        final M3SwitchView switchView = new M3SwitchView(this);
        switchView.setTheme(theme);
        switchView.setChecked(checked, false);
        switchView.setOnCheckedChangeListener(listener);
        row.addView(switchView);
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        return row;
    }

    private void startDevelop() {
        // Multi-roll: develop the roll this page is showing, not "the"
        // active roll -- a ready roll can wait on the shelf while
        // another roll shoots.
        final FilmRollStore.FilmRoll viewed = viewedRoll();
        if (viewed == null) return;
        if (!FilmRollStore.STATUS_READY_TO_DEVELOP.equals(viewed.status)
                && !FilmRollStore.STATUS_DEVELOPING.equals(viewed.status)) {
            return;
        }
        if ("developing".equals(DevelopService.phase)
                || "scanning".equals(DevelopService.phase)) {
            Toast.makeText(this, "正在冲洗中…", Toast.LENGTH_SHORT).show();
            return;
        }
        // Phase 6 (D3): the same room check as the confirm sheet, in
        // case this entry point is ever reached without it.
        if (!StorageGuard.hasRoomForRoll(this, viewed)) {
            Toast.makeText(this, "存储空间不足，先导出底片或清理照片再冲洗。",
                    Toast.LENGTH_LONG).show();
            return;
        }
        // Phase 6 (D2): record the develop conditions once, on a fresh
        // start only (status READY_TO_DEVELOP). A resume (status
        // DEVELOPING, e.g. after the process was killed) keeps the first
        // run's snapshot, and the other start paths (onResume
        // auto-resume, engine warm-up in MainActivity) never record.
        // A failed write must not block the develop itself.
        if (FilmRollStore.STATUS_READY_TO_DEVELOP.equals(viewed.status)) {
            try {
                final float devTempC = DevelopTemp.currentProfile(this).devTempC;
                final WeatherSnapshot.Snapshot weather =
                        WeatherSnapshot.cachedOrFallback(this);
                FilmRollStore.setDevelopSnapshot(this, viewed.rollId, devTempC,
                        weather == null ? null : weather.condition,
                        weather == null ? Float.NaN : weather.tempC,
                        weather == null ? null : weather.period);
            } catch (Throwable t) {
                android.util.Log.w("DarkroomActivity",
                        "develop snapshot not recorded: " + t);
            }
        }
        // No engine gate here: the develop service builds the engine
        // itself when this process has none (FilmRenderService
        // .ensureBound), so a roll must never be refused with "go
        // open the camera first". The Fotufilm path never needed the
        // engine at all (it takes the file by path).
        DevelopService.start(this, viewed.rollId);
        refresh();
    }

    private void setSpeed(boolean fast) {
        FilmRollStore.setDevelopFast(this, fast);
        DevelopService.requestSpeed(this, fast);
        refresh();
    }

    // ------------------------------------------------------------------
    // Phase 4 (weather-develop): weather refresh, cancel, re-develop,
    // confirm. The originals are never deleted by any of these: the
    // roll directory keeps every frame until the user (or a later
    // cleanup) decides otherwise.
    // ------------------------------------------------------------------

    /** The roll the page is showing: the shelf's pick when this page
     *  was opened for one, else the roll being developed, else one
     *  waiting to develop, else the shooting roll, else the newest
     *  developed roll. In every single-roll case this is the old
     *  lookup (the active roll, else the first developed roll). */
    private FilmRollStore.FilmRoll viewedRoll() {
        try {
            if (selectedRollId != null) {
                final FilmRollStore.FilmRoll picked =
                        FilmRollStore.getRoll(this, selectedRollId);
                if (picked != null) return picked;
            }
            FilmRollStore.FilmRoll shooting = null;
            FilmRollStore.FilmRoll developed = null;
            for (FilmRollStore.FilmRoll r : FilmRollStore.listRolls(this)) {
                if (FilmRollStore.STATUS_DEVELOPING.equals(r.status)) return r;
                if (FilmRollStore.STATUS_READY_TO_DEVELOP.equals(r.status)) return r;
                if (shooting == null
                        && FilmRollStore.STATUS_SHOOTING.equals(r.status)) {
                    shooting = r;
                }
                if (developed == null
                        && FilmRollStore.STATUS_DEVELOPED.equals(r.status)) {
                    developed = r;
                }
            }
            if (shooting != null) return shooting;
            return developed;
        } catch (IOException ignored) {
        }
        return null;
    }

    /** Refresh the weather snapshot. With the location permission, fetch
     *  live; without it, only ask when the user tapped "刷新天气"
     *  (manual), never on page load. */
    private void refreshWeather(boolean manual) {
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED) {
            WeatherSnapshot.fetchAsync(this, snapshot -> {
                if (!isFinishing() && !isDestroyed()) refresh();
            });
        } else if (manual) {
            // Phase 6 (D3): first ask goes straight to the system
            // dialog; after a refusal the user gets the explanation
            // sheet first, and on permanent denial only the settings
            // entry. The request code is unchanged, so the existing
            // onRequestPermissionsResult still fires.
            PermissionRationale.requestPermission(this, theme,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                    REQUEST_LOCATION, "需要定位权限",
                    "定位只用来取你所在地的天气，算冲洗温度。拒绝后仍按默认室温 20°C 冲洗，也可以去设置里再打开。");
        }
    }

    /** Cancel a running develop and roll back to "待冲洗". The service
     *  stops between frames (or at the next countdown tick); frames
     *  already scanned keep their finished photos, and the next run
     *  starts a fresh countdown. */
    private void cancelDevelop() {
        // Multi-roll: cancel the develop this page is showing.
        final FilmRollStore.FilmRoll viewed = viewedRoll();
        if (viewed == null
                || !FilmRollStore.STATUS_DEVELOPING.equals(viewed.status)) {
            return;
        }
        DevelopService.cancel(this, viewed.rollId);
        try {
            FilmRollStore.cancelDevelop(this, viewed.rollId);
        } catch (Throwable t) {
            Toast.makeText(this, "取消失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, "已取消冲洗，胶卷退回待冲洗。",
                Toast.LENGTH_SHORT).show();
        refresh();
    }

    /** Phase 6 (v1 audit S-20): confirm discarding a roll with no
     *  frames. The store refuses a roll with photos
     *  (abandonEmptyRoll), and the button only shows for an empty
     *  roll, so this sheet is the last check, not the only one. */
    private void showDiscardEmptyConfirm() {
        final FilmRollStore.FilmRoll viewed = viewedRoll();
        if (viewed == null || viewed.currentCount != 0) return;
        final String rollId = viewed.rollId;
        final M3SheetView sheet = new M3SheetView(this);
        sheet.setTheme(theme);
        sheet.setDismissOnScrimTap(true);
        final android.widget.ScrollView scroll =
                new android.widget.ScrollView(this);
        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(14), dp(18), dp(26));
        scroll.addView(content,
                new android.widget.ScrollView.LayoutParams(-1, -2));

        final LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final TextView title = new TextView(this);
        title.setText("丢弃这卷空胶卷");
        title.setTextSize(16);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(theme.onSurface);
        titleCol.addView(title);
        final TextView sub = new TextView(this);
        sub.setText(viewed.name);
        sub.setTextSize(11);
        sub.setTextColor(theme.onSurfaceVariant);
        titleCol.addView(sub);
        header.addView(titleCol);
        final TextView cancel = tonalPill("取消");
        cancel.setOnClickListener(v -> sheet.hide());
        header.addView(cancel);
        final LinearLayout.LayoutParams headerLp =
                new LinearLayout.LayoutParams(-1, -2);
        headerLp.bottomMargin = dp(12);
        content.addView(header, headerLp);

        final TextView body = new TextView(this);
        body.setText("本卷一张照片都没拍。丢弃后它会从胶卷架上消失，不影响已出片和其他卷。");
        body.setTextSize(14);
        body.setTextColor(theme.onSurfaceVariant);
        body.setLineSpacing(0, 1.35f);
        final LinearLayout.LayoutParams bodyLp =
                new LinearLayout.LayoutParams(-1, -2);
        bodyLp.bottomMargin = dp(16);
        content.addView(body, bodyLp);

        final TextView confirm = actionButton("丢弃本卷",
                theme.primary, theme.onPrimary);
        confirm.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            sheet.hide();
            discardEmptyRoll(rollId);
        });
        content.addView(confirm,
                new LinearLayout.LayoutParams(-1, -2));

        sheet.setContent(scroll);
        sheet.show((android.view.ViewGroup) getWindow().getDecorView());
    }

    /** Phase 6 (v1 audit S-20): drop the viewed roll when it has no
     *  frames. The store re-checks the count (a roll with photos
     *  throws there), and the page finishes afterwards: the roll is
     *  gone, so there is nothing left for this page to show. */
    private void discardEmptyRoll(final String rollId) {
        final FilmRollStore.FilmRoll viewed = viewedRoll();
        if (viewed == null || !rollId.equals(viewed.rollId)) return;
        if (viewed.currentCount != 0) {
            Toast.makeText(this, "本卷已有照片，不能丢弃。",
                    Toast.LENGTH_LONG).show();
            refresh();
            return;
        }
        try {
            FilmRollStore.abandonEmptyRoll(this, rollId);
        } catch (Throwable t) {
            Toast.makeText(this, "丢弃失败：" + t.getMessage(),
                    Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, "空胶卷已丢弃。", Toast.LENGTH_SHORT).show();
        finish();
    }

    /** Send a DEVELOPED roll back to "待冲洗" for a re-wash: the user
     *  re-tunes the heater slider or the paper, then starts again. The
     *  finished photos are forgotten (their album files stay), the
     *  originals are re-rendered from scratch. */
    private void redevelop() {
        final FilmRollStore.FilmRoll viewed = viewedRoll();
        if (viewed == null
                || !FilmRollStore.STATUS_DEVELOPED.equals(viewed.status)) {
            return;
        }
        try {
            FilmRollStore.resetForRedevelop(this, viewed.rollId);
        } catch (Throwable t) {
            Toast.makeText(this, "重冲失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, "已退回待冲洗，调好温度或相纸后再洗一遍。",
                Toast.LENGTH_SHORT).show();
        refresh();
    }

    /** Confirm a DEVELOPED roll: the finished photos stand, the roll is
     *  marked done, and the re-develop / confirm buttons go away. The
     *  originals are still kept in the private roll directory. */
    private void confirmDeveloped() {
        final FilmRollStore.FilmRoll viewed = viewedRoll();
        if (viewed == null
                || !FilmRollStore.STATUS_DEVELOPED.equals(viewed.status)) {
            return;
        }
        try {
            FilmRollStore.setDevelopConfirmed(this, viewed.rollId, true);
        } catch (Throwable t) {
            Toast.makeText(this, "确认失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, "已确认出片。原始底片仍保留在应用私有目录中。",
                Toast.LENGTH_SHORT).show();
        refresh();
    }

    private static String weatherLineText(WeatherSnapshot.Snapshot snapshot) {
        if (snapshot != null && snapshot.isLive()) {
            return "天气：" + snapshot.condition + " · "
                    + Math.round(snapshot.tempC) + "°C · " + snapshot.period;
        }
        final String period = snapshot == null ? "" : snapshot.period;
        return "天气未定位 · 默认室温 20°C · " + period;
    }

    private static String heaterLabelText(float tempC) {
        return "药水 " + String.format(Locale.US, "%.1f", tempC) + "°C";
    }

    // ------------------------------------------------------------------
    // Refresh (cheap; the grid rebuilds only when its signature changes).
    // ------------------------------------------------------------------

    private void refresh() {
        // Multi-roll: the page shows the shelf's pick when opened for
        // one, else the roll in play (see viewedRoll). `active` is gone
        // here on purpose: with several rolls around, "the active roll"
        // is not necessarily the roll this page is showing.
        final FilmRollStore.FilmRoll viewed = viewedRoll();

        final boolean fast = FilmRollStore.isDevelopFast(this);
        speedSwitch.setSelected(fast ? 1 : 0);

        // Phase 4 (weather-develop): the temperature panel follows the
        // stored mode and the latest snapshot. setSelected never fires
        // the listener, so the 500 ms poll cannot loop; the slider is
        // only moved by the poll when the finger is off it and the
        // stored temperature actually changed (setProgress with
        // fromUser=false is ignored by the listener).
        final WeatherSnapshot.Snapshot weather =
                WeatherSnapshot.cachedOrFallback(this);
        weatherLine.setText(weatherLineText(weather));
        tempPanelLine.setText(DevelopTemp.panelLine(this, fast));
        modeSegmented.setSelected(DevelopTemp.getMode(this));
        final boolean heaterMode =
                DevelopTemp.getMode(this) == DevelopTemp.MODE_HEATER;
        heaterRow.setVisibility(heaterMode ? View.VISIBLE : View.GONE);
        if (heaterMode && !heaterTracking) {
            final int step = Math.round((DevelopTemp.getHeaterTempC(this)
                    - DevelopTemp.HEATER_MIN_C) / DevelopTemp.HEATER_STEP_C);
            if (heaterSeek.getProgress() != step) heaterSeek.setProgress(step);
            heaterLabel.setText(heaterLabelText(DevelopTemp.getHeaterTempC(this)));
        }

        if (viewed == null) {
            rollInfo.setText("没有进行中的胶卷");
            statusDetail.setText("去胶卷页装一卷开始拍。");
            setProgress(0f, "", "");
        } else if (viewed != null) {
            rollInfo.setText(rollHeader(viewed));
            statusDetail.setText("胶片：" + filmDisplayName(viewed.filmStock)
                    + " · 已拍 " + viewed.currentCount + "/" + viewed.size
                    + " · " + statusText(viewed.status)
                    // Phase 4: a confirmed roll says so on its status line.
                    + (viewed.developConfirmed ? " · 已确认出片" : ""));
        }

        final boolean canDevelop = viewed != null
                && (FilmRollStore.STATUS_READY_TO_DEVELOP.equals(viewed.status)
                || FilmRollStore.STATUS_DEVELOPING.equals(viewed.status));
        developButton.setVisibility(canDevelop ? View.VISIBLE : View.GONE);
        speedSwitch.setVisibility(canDevelop ? View.VISIBLE : View.GONE);
        // Phase 6 (v1 audit S-20): a roll with no frames at all is
        // dead weight -- the old code had abandonEmptyRoll but no
        // caller, so an empty READY roll could only sit on the shelf
        // forever (its darkroom "fail" prompt looped, M-17). The
        // button shows only for an empty roll that is not shooting
        // and not developing: the roll in progress is not discardable
        // from here, and a roll with even one frame is never offered
        // (abandonEmptyRoll also refuses it at the store).
        final boolean canDiscardEmpty = viewed != null
                && viewed.currentCount == 0
                && (FilmRollStore.STATUS_READY_TO_DEVELOP.equals(viewed.status)
                || FilmRollStore.STATUS_DEVELOPED.equals(viewed.status));
        discardEmptyButton.setVisibility(
                canDiscardEmpty ? View.VISIBLE : View.GONE);

        if (viewed != null && FilmRollStore.STATUS_DEVELOPING.equals(viewed.status)) {
            developButton.setText("继续冲洗扫描");
        } else {
            developButton.setText("开始冲洗扫描");
        }

        // Phase 4 (weather-develop): cancel while the service is
        // developing or scanning; re-develop / confirm once the roll is
        // DEVELOPED and not yet confirmed.
        // Multi-roll: the live progress numbers belong to the roll the
        // service is working on (DevelopService.currentRollId). When the
        // viewed roll is a different one, its countdown is not running
        // here -- show "interrupted" instead of another roll's numbers.
        final boolean liveDeveloping = viewed != null
                && FilmRollStore.STATUS_DEVELOPING.equals(viewed.status)
                && viewed.rollId.equals(DevelopService.currentRollId);
        final boolean cancelling = liveDeveloping
                && ("developing".equals(DevelopService.phase)
                || "scanning".equals(DevelopService.phase));
        cancelButton.setVisibility(cancelling ? View.VISIBLE : View.GONE);
        // Negatives manager: a frame whose original is cleared cannot be
        // rendered again, so a roll with any cleared original cannot be
        // re-developed. Confirming is still fine -- the finished photos
        // stand either way.
        boolean anyCleared = false;
        if (viewed != null) {
            for (FilmRollStore.ShotFrame f : viewed.frames) {
                if (f.originalCleared) {
                    anyCleared = true;
                    break;
                }
            }
        }
        final boolean canRewash = viewed != null
                && FilmRollStore.STATUS_DEVELOPED.equals(viewed.status)
                && !viewed.developConfirmed
                && !anyCleared;
        final boolean canConfirm = viewed != null
                && FilmRollStore.STATUS_DEVELOPED.equals(viewed.status)
                && !viewed.developConfirmed;
        redevelopButton.setVisibility(canRewash ? View.VISIBLE : View.GONE);
        confirmButton.setVisibility(canConfirm ? View.VISIBLE : View.GONE);

        // Phase 6 (D3): the low-storage strip. The 500 ms poll keeps it
        // current without any extra timer.
        if (viewed != null && StorageGuard.isLowStorage(this)) {
            final long free = StorageGuard.availableBytes(this);
            storageBanner.setText("存储空间不足（剩余 "
                    + FilmRollStore.formatSize(Math.max(0, free))
                    + "），请先导出底片或清理照片，免得冲洗到一半没地方写。");
            storageBanner.setVisibility(View.VISIBLE);
        } else {
            storageBanner.setVisibility(View.GONE);
        }

        // Phase 6 (D1/D2): the DEVELOPED roll's originals row. The size
        // is the sum of the frames that still have an original; a
        // cleared roll shows the button greyed as "已清理".
        final boolean developed = viewed != null
                && FilmRollStore.STATUS_DEVELOPED.equals(viewed.status);
        long originalsBytes = 0;
        if (developed) {
            try {
                originalsBytes =
                        FilmRollStore.rollOriginalsBytes(this, viewed.rollId);
            } catch (Throwable ignored) {
            }
        }
        negativesInfo.setVisibility(developed ? View.VISIBLE : View.GONE);
        exportRollButton.setVisibility(
                developed && originalsBytes > 0 ? View.VISIBLE : View.GONE);
        clearNegativesButton.setVisibility(
                developed ? View.VISIBLE : View.GONE);
        if (developed) {
            negativesInfo.setText("原始底片共 "
                    + FilmRollStore.formatSize(originalsBytes)
                    + " · 成片已在相册，不受影响");
            clearNegativesButton.setEnabled(originalsBytes > 0);
            clearNegativesButton.setAlpha(originalsBytes > 0 ? 1f : 0.45f);
            clearNegativesButton.setText(originalsBytes > 0
                    ? "清理本卷原始底片缓存（保留已出成片）"
                    : "原始底片已清理");
        }

        if (viewed != null && FilmRollStore.STATUS_DEVELOPING.equals(viewed.status)) {
            if (liveDeveloping && "developing".equals(DevelopService.phase)) {
                final long total = Math.max(1, DevelopService.developTotalMs);
                final long remaining = Math.max(0, DevelopService.developRemainingMs);
                final float done = 1f - (float) remaining / (float) total;
                setProgress(done, developStageName(done, remaining),
                        developStageDesc(done));
            } else if (liveDeveloping && "scanning".equals(DevelopService.phase)) {
                final int total = Math.max(1, DevelopService.totalCount);
                final int doneCount = Math.min(DevelopService.scannedCount, total);
                final int showing = Math.min(doneCount + 1, total);
                setProgress((float) doneCount / (float) total,
                        "扫描中 · 正在扫描第 " + showing + "/" + total + " 张", "");
            } else if (liveDeveloping && "failed".equals(DevelopService.phase)) {
                setProgress(0f, "冲洗失败",
                        DevelopService.error == null ? "" : DevelopService.error);
            } else {
                setProgress(0f, "冲洗已中断", "点“继续冲洗扫描”可恢复。");
            }
        } else if (viewed != null && FilmRollStore.STATUS_READY_TO_DEVELOP.equals(viewed.status)) {
            // Phase 4: the wait is the temperature-scaled total, not the
            // flat 10 minutes / 1 minute the old text promised.
            final long totalS = Math.max(1,
                    DevelopTemp.scaledTotalMs(this, fast) / 1000);
            final String totalText = fast ? "约 " + totalS + " 秒"
                    : "约 " + (totalS / 60) + " 分" + (totalS % 60) + " 秒";
            setProgress(0f, "本卷待冲洗",
                    "点“开始冲洗扫描”。"
                    + (fast ? "当前为 10x 快速模拟（" + totalText + "）。"
                    : "当前为真实时间（" + totalText + "）。"));
        } else if (viewed != null && FilmRollStore.STATUS_DEVELOPED.equals(viewed.status)) {
            setProgress(1f, "已出片", "点一张照片查看。原片已存入相册。");
        } else if (viewed == null) {
            // Already set above.
        } else {
            setProgress(0f, "", "");
        }

        rebuildGridIfChanged(viewed);
    }

    /** Set the develop progress bar (0..1), the fixed stage line
     *  beside it, the fixed description line under it, and the
     *  percentage. The description line hides itself when empty. */
    private void setProgress(float done, String stage, String desc) {
        final float f = Math.max(0f, Math.min(1f, done));
        final int fillW = Math.round(f * 1000f);
        progressFill.setLayoutParams(
                new LinearLayout.LayoutParams(0, dp(8), fillW));
        progressRest.setLayoutParams(
                new LinearLayout.LayoutParams(0, dp(8), 1000 - fillW));
        stageText.setText(stage);
        if (desc == null || desc.isEmpty()) {
            stageDesc.setVisibility(View.GONE);
        } else {
            stageDesc.setText(desc);
            stageDesc.setVisibility(View.VISIBLE);
        }
        progressPct.setText(Math.round(f * 100f) + "%");
    }

    /** The darkroom stage name for how far through the develop
     *  countdown this roll is, in real darkroom order: mix, develop,
     *  stop, fix, wash, dry. Short enough to sit on one fixed line
     *  next to the percentage; the time rolls, the line does not. */
    private static String developStageName(float done, long remainingMs) {
        final String left = " · 剩余 " + formatMs(remainingMs);
        if (done < 0.08f) return "配药中" + left;
        if (done < 0.45f) return "显影中" + left;
        if (done < 0.55f) return "停显中" + left;
        if (done < 0.80f) return "定影中" + left;
        if (done < 0.92f) return "水洗中" + left;
        return "干燥中" + left;
    }

    /** The one-line description for the current develop stage,
     *  shown fixed under the stage line. */
    private static String developStageDesc(float done) {
        if (done < 0.08f) return "正在调配显影液与定影液";
        if (done < 0.45f) return "影像正在药液中慢慢浮现";
        if (done < 0.55f) return "停显液正在终止显影";
        if (done < 0.80f) return "正在把影像固定在底片上";
        if (done < 0.92f) return "流水正在洗去残留药液";
        return "底片正在阴凉处晾干";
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
            final View cellView = buildCell(i, frame, cell,
                    roll.filmStock, roll.printStock);
            final GridLayout.LayoutParams lp = new GridLayout.LayoutParams(
                    GridLayout.spec(i / 6), GridLayout.spec(i % 6));
            lp.width = cell;
            lp.height = cell + dp(18);
            lp.setMargins(gap, gap, gap, gap);
            frameGrid.addView(cellView, lp);
        }
        // Frame labels are built fresh on every rebuild, so they need
        // the font applied here, not just once in buildUi.
        AppFonts.applyTo(frameGrid);
    }

    private View buildCell(int index, FilmRollStore.ShotFrame frame, int cell,
            String film, String paper) {
        final LinearLayout cellView = new LinearLayout(this);
        cellView.setOrientation(LinearLayout.VERTICAL);
        cellView.setGravity(Gravity.CENTER_HORIZONTAL);
        if (frame != null && frame.finishedUri != null) {
            final ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackgroundColor(theme.surfaceContainerHighest);
            thumb.setTag(frame.finishedUri);
            cellView.addView(thumb, new LinearLayout.LayoutParams(cell, cell));
            loadThumbnail(thumb, frame.finishedUri);
            final String uri = frame.finishedUri;
            cellView.setOnClickListener(v -> {
                // Linkage: an explicit jump back to the home editor, not
                // the system's "open with" chooser. MainActivity loads
                // the photo into its canvas and adopts the roll's film
                // and paper, so the user keeps editing in this app.
                final Intent intent = new Intent(DarkroomActivity.this,
                        MainActivity.class);
                intent.putExtra(MainActivity.EXTRA_OPEN_PHOTO_URI, uri);
                intent.putExtra(MainActivity.EXTRA_OPEN_PHOTO_FILM, film);
                intent.putExtra(MainActivity.EXTRA_OPEN_PHOTO_PAPER, paper);
                intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP
                        | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    startActivity(intent);
                } catch (Throwable t) {
                    Toast.makeText(DarkroomActivity.this,
                            "打不开这张照片：" + t.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        } else if (frame != null) {
            final TextView box = new TextView(this);
            box.setText(String.valueOf(index + 1));
            box.setTextSize(18);
            box.setTextColor(theme.onSurface);
            box.setGravity(Gravity.CENTER);
            box.setBackground(cardBg(theme.surfaceContainerHighest, dp(8)));
            cellView.addView(box, new LinearLayout.LayoutParams(cell, cell));
        } else {
            final TextView box = new TextView(this);
            box.setText("·");
            box.setTextSize(18);
            box.setTextColor(theme.outline);
            box.setGravity(Gravity.CENTER);
            box.setBackground(cardBg(theme.surfaceContainerLow, dp(8)));
            cellView.addView(box, new LinearLayout.LayoutParams(cell, cell));
        }
        final TextView label = new TextView(this);
        label.setText("第 " + (index + 1) + " 张");
        label.setTextSize(11);
        label.setTextColor(theme.onSurfaceVariant);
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
