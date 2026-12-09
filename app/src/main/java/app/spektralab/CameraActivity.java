package app.spektralab;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.DngCreator;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaActionSound;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Range;
import android.util.Rational;
import android.util.Size;
import android.util.SparseIntArray;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import app.spektralab.engine.FotuFilm;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Phase 1: minimal camera capture -- viewfinder, shutter, one finished picture.
 *
 * <p>Preview and full rendering are strictly separated (AGENT_RULES §2.1):
 * the preview is the plain Camera2 stream on a TextureView, and the spectral
 * pipeline never runs on a preview frame. Only after the shutter does one
 * full render happen, on a background thread, through FilmRenderService.
 *
 * <p>Capture prefers DNG/RAW: when this camera reports RAW_SENSOR the still
 * is written with DngCreator; otherwise the still is a high-quality JPEG
 * straight from the ImageReader, and FilmRenderService takes the bitmap path.
 *
 * <p>Permission (AGENT_RULES §6): CAMERA is asked when this page opens. If
 * it is refused, the page says so and goes back to the main screen -- there
 * is no silent fallback, and nothing is captured without it.
 */
public class CameraActivity extends Activity {

    private static final int REQUEST_CAMERA_PERMISSION = 1;

    /** Phase 2 linkage: the result extra carrying the finished photo's album
     *  Uri back to MainActivity, which opens it in the editor. Realistic
     *  mode sets no result (nothing is developed yet). */
    public static final String EXTRA_FINISHED_URI = "finishedUri";

    private static final SparseIntArray ORIENTATIONS = new SparseIntArray();

    static {
        ORIENTATIONS.append(Surface.ROTATION_0, 90);
        ORIENTATIONS.append(Surface.ROTATION_90, 0);
        ORIENTATIONS.append(Surface.ROTATION_180, 270);
        ORIENTATIONS.append(Surface.ROTATION_270, 180);
    }

    private AutoFitTextureView previewView;
    private TextView statusText;
    private Button shutterButton;

    /** Phase 2: realistic mode -- the film switcher, the roll button, the cut button. */
    private Button filmButton;
    private Button rollButton;
    private Button cutButton;
    private boolean realisticMode = false;
    private volatile FilmRollStore.FilmRoll currentRoll;
    private volatile File captureTarget;
    private String selectedFilm;
    private String selectedPaper;
    private MediaActionSound shutterSound;

    /** Detail pass: device capability caps, read once per open (see
     *  readCaps). Every control button checks its cap before acting, so a
     *  phone that cannot do something never offers it. */
    private Range<Integer> evRange;
    private Rational evStep;
    private boolean hasFlash;
    private int[] awbModes;
    private boolean canMeterRegions;
    private Rect activeArray;
    private boolean manualSensor;
    private Range<Long> exposureRange;
    private Range<Integer> isoRange;
    private float maxZoom = 1f;
    private long minFrameDurationNs = 33_333_333L;
    /** Detail pass: the three rear lenses, resolved per open (see
     *  resolveLenses). mainId is the CDD primary rear camera; wideId and
     *  teleId are the rear cameras with the smallest / largest 35 mm
     *  equivalent focal length. When a bucket has no distinct camera,
     *  teleZoom carries the digital-zoom ratio instead. */
    private String wideId;
    private String mainId;
    private String teleId;
    private float teleZoom = 1f;
    private float zoomFactor = 1f;
    private Surface previewSurface;
    /** Detail pass: the Fotufilm catalog, read once per page, for the
     *  engine-2 film button and its display names. */
    private List<FotuFilm.Stock> fotuStocks;
    /** Detail pass: the shooting-control buttons and the settings panel
     *  (gear). The panel holds the realistic-mode switch, which used to
     *  live as a pill on the home screen. */
    private Button evButton;
    private Button flashButton;
    private Button wbButton;
    private Button meteringButton;
    private Button shutterSpeedButton;
    private Button isoButton;
    private Button lensButton;
    private Button engineButton;
    private Button gearButton;
    private LinearLayout settingsPanel;
    private Button realisticToggleButton;

    private boolean permissionGranted = false;
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private ImageReader captureReader;
    private CameraCharacteristics characteristics;
    private boolean captureRaw = false;
    private Size previewSize;
    private int sensorOrientation = 0;

    /** The still's result, for DngCreator; the image that arrived first. */
    private TotalCaptureResult pendingResult;
    private Image pendingRawImage;

    private volatile boolean rendering = false;

    /** True while manager.openCamera has been called and its callback has
     *  not arrived yet. startCamera is reachable from four main-thread
     *  entry points (onCreate, the permission result, onResume, and the
     *  surface listener); without this flag the first tap opened the camera
     *  twice -- once from the permission result, once from onResume -- and
     *  the two opens fought over one device (CAMERA_ERROR (3),
     *  createStreamLocked). The guard is checked and set on the main thread
     *  only; the callbacks clear it from the camera handler thread, hence
     *  volatile. */
    private volatile boolean cameraOpening = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        // Phase 2: the mode switch (now in this page's settings panel, not
        // the home pill) and the film the next immediate render -- or the
        // next roll -- starts on, for the active engine. The Fotufilm
        // fallback is the catalog's first stock; an empty catalog means no
        // Fotufilm stocks shipped, and the engine switch then has nothing
        // to switch to.
        realisticMode = FilmRollStore.isRealisticMode(this);
        fotuStocks = FotuFilm.readCatalog(this);
        final String fotuFallback = fotuStocks.isEmpty() ? null
                : FotuFilm.PREFIX + fotuStocks.get(0).id;
        selectedFilm = FilmRollStore.getActiveFilmPreset(this, fotuFallback);
        selectedPaper = FilmPresets.byFilm(selectedFilm).printStock;
        // Detail pass: resolve the three lenses and read the chosen
        // camera's caps before anything opens, so the control buttons are
        // correct from the first frame.
        resolveLensesAndCaps();
        refreshControlButtons();
        shutterSound = new MediaActionSound();
        shutterSound.load(MediaActionSound.SHUTTER_CLICK);
        if (checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            permissionGranted = true;
            startCameraWhenReady();
        } else {
            requestPermissions(new String[]{Manifest.permission.CAMERA},
                    REQUEST_CAMERA_PERMISSION);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (permissionGranted && !rendering && cameraDevice == null) {
            startCameraWhenReady();
        }
        refreshControlButtons();
        refreshRollUi();
    }

    @Override
    protected void onDestroy() {
        if (shutterSound != null) {
            try {
                shutterSound.release();
            } catch (Throwable ignored) {
            }
            shutterSound = null;
        }
        super.onDestroy();
    }

    @Override
    protected void onPause() {
        closeCamera();
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        if (requestCode != REQUEST_CAMERA_PERMISSION) return;
        if (grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            permissionGranted = true;
            startCameraWhenReady();
        } else {
            Toast.makeText(getApplicationContext(), "没有相机权限，无法拍摄。",
                    Toast.LENGTH_LONG).show();
            finish();
        }
    }

    // ------------------------------------------------------------------ UI

    private void buildUi() {
        final FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        // Phase 2: the view sizes itself to the preview buffer's aspect
        // ratio and centres itself -- no more forced-fullscreen stretch.
        // (The Phase 1 transform matrix is gone: it did nothing in
        // portrait, which is why build #20 still looked squashed.)
        previewView = new AutoFitTextureView(this);
        previewView.setLayoutParams(new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        root.addView(previewView);

        final Button close = new Button(this);
        close.setText("关闭");
        close.setOnClickListener(v -> finish());
        final FrameLayout.LayoutParams closeLp = new FrameLayout.LayoutParams(
                -2, -2, Gravity.TOP | Gravity.END);
        closeLp.topMargin = dp(16);
        closeLp.rightMargin = dp(16);
        root.addView(close, closeLp);

        final LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setGravity(Gravity.CENTER_HORIZONTAL);
        final FrameLayout.LayoutParams bottomLp = new FrameLayout.LayoutParams(
                -1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        bottomLp.bottomMargin = dp(32);
        // Phase 2: film switcher, roll page, early cut -- above the status line.
        final LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_HORIZONTAL);
        filmButton = new Button(this);
        filmButton.setText("Portra 400");
        filmButton.setOnClickListener(v -> cycleFilm());
        topRow.addView(filmButton, rowBtnLp());
        rollButton = new Button(this);
        rollButton.setText("胶卷");
        rollButton.setOnClickListener(v ->
                startActivity(new Intent(this, FilmRollActivity.class)));
        topRow.addView(rollButton, rowBtnLp());
        cutButton = new Button(this);
        cutButton.setText("剪片");
        cutButton.setVisibility(View.GONE);
        cutButton.setOnClickListener(v -> confirmCut());
        topRow.addView(cutButton, rowBtnLp());
        // Detail pass: the settings gear. It opens the panel below, which
        // holds the realistic-mode switch (moved in from the home pill).
        gearButton = new Button(this);
        gearButton.setText("设置");
        gearButton.setOnClickListener(v -> {
            if (settingsPanel != null) {
                settingsPanel.setVisibility(
                        settingsPanel.getVisibility() == View.VISIBLE
                                ? View.GONE : View.VISIBLE);
            }
        });
        topRow.addView(gearButton, rowBtnLp());
        bottom.addView(topRow, new LinearLayout.LayoutParams(-1, -2));
        // Detail pass: the shooting controls, one small button each, in a
        // horizontal scroll -- exposure, flash, white balance, metering,
        // shutter, ISO, lens, engine. Each cycles its options and
        // re-applies them to the live preview. Buttons a device cannot
        // support are hidden by refreshControlButtons (see readCaps).
        final HorizontalScrollView controlsScroll = new HorizontalScrollView(this);
        final LinearLayout controlsRow = new LinearLayout(this);
        controlsRow.setOrientation(LinearLayout.HORIZONTAL);
        controlsRow.setGravity(Gravity.CENTER);
        evButton = controlBtn("曝光 ±0");
        evButton.setOnClickListener(v -> cycleEv());
        controlsRow.addView(evButton);
        flashButton = controlBtn("闪光：关");
        flashButton.setOnClickListener(v -> cycleFlash());
        controlsRow.addView(flashButton);
        wbButton = controlBtn("白平衡：自动");
        wbButton.setOnClickListener(v -> cycleWb());
        controlsRow.addView(wbButton);
        meteringButton = controlBtn("测光：矩阵");
        meteringButton.setOnClickListener(v -> cycleMetering());
        controlsRow.addView(meteringButton);
        shutterSpeedButton = controlBtn("快门：自动");
        shutterSpeedButton.setOnClickListener(v -> cycleShutter());
        controlsRow.addView(shutterSpeedButton);
        isoButton = controlBtn("ISO：自动");
        isoButton.setOnClickListener(v -> cycleIso());
        controlsRow.addView(isoButton);
        lensButton = controlBtn("镜头：主");
        lensButton.setOnClickListener(v -> cycleLens());
        controlsRow.addView(lensButton);
        engineButton = controlBtn("引擎：SpektraLab");
        engineButton.setOnClickListener(v -> switchEngine());
        controlsRow.addView(engineButton);
        controlsScroll.addView(controlsRow,
                new LinearLayout.LayoutParams(-2, -2));
        final LinearLayout.LayoutParams controlsLp =
                new LinearLayout.LayoutParams(-1, -2);
        controlsLp.topMargin = dp(8);
        bottom.addView(controlsScroll, controlsLp);
        // Detail pass: the settings panel, hidden until the gear opens it.
        // The realistic-mode switch lives here now, not on the home screen:
        // it belongs to the camera, and the home screen no longer carries it.
        settingsPanel = new LinearLayout(this);
        settingsPanel.setOrientation(LinearLayout.VERTICAL);
        settingsPanel.setVisibility(View.GONE);
        realisticToggleButton = new Button(this);
        realisticToggleButton.setTextSize(13);
        realisticToggleButton.setOnClickListener(v -> {
            final boolean next = !FilmRollStore.isRealisticMode(CameraActivity.this);
            FilmRollStore.setRealisticMode(CameraActivity.this, next);
            realisticMode = next;
            Toast.makeText(getApplicationContext(), next
                    ? "拟真模式已开：拍完不直接出片，按胶卷走。"
                    : "拟真模式已关：拍完即出片。", Toast.LENGTH_SHORT).show();
            refreshControlButtons();
            refreshRollUi();
        });
        settingsPanel.addView(realisticToggleButton,
                new LinearLayout.LayoutParams(-1, -2));
        final TextView settingsNote = new TextView(this);
        settingsNote.setText("拟真模式开：快门只存原片，不弹预览，不进相册；"
                + "满卷或剪片后去冲洗室冲洗。关：拍完即渲染出片。");
        settingsNote.setTextSize(11);
        settingsNote.setTextColor(0xFFBBBBBB);
        settingsNote.setPadding(0, dp(4), 0, 0);
        settingsPanel.addView(settingsNote, new LinearLayout.LayoutParams(-1, -2));
        final LinearLayout.LayoutParams panelLp =
                new LinearLayout.LayoutParams(-1, -2);
        panelLp.topMargin = dp(8);
        bottom.addView(settingsPanel, panelLp);
        statusText = new TextView(this);
        statusText.setText("取景中");
        statusText.setTextColor(0xFFFFFFFF);
        statusText.setTextSize(14);
        statusText.setGravity(Gravity.CENTER);
        bottom.addView(statusText, new LinearLayout.LayoutParams(-1, -2));
        shutterButton = new Button(this);
        shutterButton.setText("拍照");
        shutterButton.setOnClickListener(v -> takePicture());
        final LinearLayout.LayoutParams shutterLp =
                new LinearLayout.LayoutParams(dp(160), dp(56));
        shutterLp.topMargin = dp(12);
        bottom.addView(shutterButton, shutterLp);
        root.addView(bottom, bottomLp);
        setContentView(root);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private LinearLayout.LayoutParams rowBtnLp() {
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(dp(4), 0, dp(4), 0);
        return lp;
    }

    /** Detail pass: one small control button for the scrollable row. */
    private Button controlBtn(String text) {
        final Button b = new Button(this);
        b.setText(text);
        b.setTextSize(12);
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(dp(2), 0, dp(2), 0);
        b.setLayoutParams(lp);
        return b;
    }

    /** Detail pass: the film's display name for the active engine. The
     *  engine-1 list is FilmPresets; a fotu: stock looks its name up in
     *  the catalog (read once in onCreate). */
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

    private void setStatus(final String text) {
        if (statusText != null) statusText.setText(text);
    }

    // ------------------------------------------------------------------ Phase 2: roll UI

    /** UI thread only. Keeps the film/roll/cut buttons and the shutter in
     *  sync with the roll. A roll is NEVER created here: loading a roll
     *  (and choosing its size) is the roll page's job, so the first camera
     *  entry in realistic mode does not silently pre-empt the size choice
     *  with a 36. With no roll in play the shutter is disabled and the
     *  status points at the roll page. */
    private void refreshRollUi() {
        if (filmButton == null || rollButton == null || cutButton == null) return;
        if (!realisticMode) {
            filmButton.setText(filmDisplayName(selectedFilm));
            rollButton.setText("胶卷");
            cutButton.setVisibility(View.GONE);
            if (!rendering) shutterButton.setEnabled(true);
            return;
        }
        try {
            FilmRollStore.init(this);
            currentRoll = FilmRollStore.getActiveRoll(this);
        } catch (Throwable t) {
            Toast.makeText(getApplicationContext(), "胶卷打不开：" + t.getMessage(),
                    Toast.LENGTH_LONG).show();
            currentRoll = null;
        }
        if (currentRoll == null) {
            filmButton.setText(filmDisplayName(selectedFilm));
            rollButton.setText("装卷");
            cutButton.setVisibility(View.GONE);
            shutterButton.setEnabled(false);
            if (!rendering) setStatus("没有胶卷，去胶卷页装一卷。");
            return;
        }
        filmButton.setText(filmDisplayName(currentRoll.filmStock));
        if (FilmRollStore.STATUS_SHOOTING.equals(currentRoll.status)) {
            rollButton.setText("胶卷 " + currentRoll.currentCount + "/" + currentRoll.size);
            cutButton.setVisibility(currentRoll.currentCount > 0 ? View.VISIBLE : View.GONE);
            if (!rendering) shutterButton.setEnabled(true);
            if (!rendering) {
                setStatus("已拍第 " + currentRoll.currentCount + "/" + currentRoll.size + " 张");
            }
        } else if (FilmRollStore.STATUS_READY_TO_DEVELOP.equals(currentRoll.status)) {
            rollButton.setText("待冲洗");
            cutButton.setVisibility(View.GONE);
            shutterButton.setEnabled(false);
            if (!rendering) setStatus("本卷已拍满，去胶卷页冲洗。");
        } else {
            rollButton.setText("冲洗中");
            cutButton.setVisibility(View.GONE);
            shutterButton.setEnabled(false);
            if (!rendering) setStatus("本卷正在冲洗，去胶卷页查看进度。");
        }
    }

    /** Detail pass: cycle the film preset for the ACTIVE engine (the roll's
     *  film until developing). Engine 1 cycles FilmPresets; engine 2 cycles
     *  the Fotufilm catalog. The engine switch (switchEngine) is what
     *  changes engines; this button never jumps engines on its own. */
    private void cycleFilm() {
        try {
            if (FilmRollStore.getEngine(this) == FilmRollStore.ENGINE_FOTUFILM) {
                final String next = FilmRollStore.cycleFotuFilmPreset(
                        this, fotuStocks, fotuFallback());
                selectedFilm = next;
                // The Fotufilm render path ignores printStock (it uses the
                // stock's default medium); the paper stays the default.
                selectedPaper = FilmRenderService.DEFAULT_PAPER;
                Toast.makeText(getApplicationContext(), "胶片：" + filmDisplayName(next),
                        Toast.LENGTH_SHORT).show();
            } else {
                final FilmPresets.Preset next = FilmRollStore.cycleFilmPreset(this);
                selectedFilm = next.filmStock;
                selectedPaper = next.printStock;
                Toast.makeText(getApplicationContext(), "胶片：" + next.displayName,
                        Toast.LENGTH_SHORT).show();
            }
            refreshControlButtons();
            refreshRollUi();
        } catch (Throwable t) {
            Toast.makeText(getApplicationContext(), "换片失败：" + t.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    /** The Fotufilm fallback: the catalog's first stock, or null when the
     *  catalog is empty (no Fotufilm stocks shipped). */
    private String fotuFallback() {
        if (fotuStocks == null || fotuStocks.isEmpty()) return null;
        return FotuFilm.PREFIX + fotuStocks.get(0).id;
    }

    // ------------------------------------------------------------------
    // Detail pass: shooting controls (exposure, flash, white balance,
    // metering, shutter, ISO, lens, engine) and the settings panel.
    // ------------------------------------------------------------------

    /** Bring every control button's text and visibility in line with the
     *  stored settings and the device caps (readCaps). Called on entry,
     *  after the camera opens, and after any control changes. In manual
     *  exposure the AE-only controls (exposure compensation, flash,
     *  metering) stay visible but read "手动" and do nothing when tapped:
     *  hiding them would look like the row broke. */
    private void refreshControlButtons() {
        if (evButton == null) return;
        final boolean manual = CameraSettings.isManual(this);
        evButton.setText("曝光 " + (manual ? "手动"
                : CameraSettings.evLabel(CameraSettings.getEv(this))));
        evButton.setVisibility(evRange == null ? View.GONE : View.VISIBLE);
        flashButton.setText("闪光：" + (manual ? "手动"
                : CameraSettings.flashLabel(CameraSettings.getFlash(this))));
        flashButton.setVisibility(hasFlash ? View.VISIBLE : View.GONE);
        wbButton.setText("白平衡：" + CameraSettings.wbLabel(CameraSettings.getWb(this)));
        wbButton.setVisibility(awbModes == null || awbModes.length == 0
                ? View.GONE : View.VISIBLE);
        meteringButton.setText("测光：" + (manual ? "手动"
                : CameraSettings.meteringLabel(CameraSettings.getMetering(this))));
        meteringButton.setVisibility(canMeterRegions ? View.VISIBLE : View.GONE);
        shutterSpeedButton.setText("快门："
                + CameraSettings.shutterLabel(CameraSettings.getShutterNs(this)));
        shutterSpeedButton.setVisibility(manualSensor ? View.VISIBLE : View.GONE);
        isoButton.setText("ISO：" + (CameraSettings.getIso(this) == CameraSettings.ISO_AUTO
                ? "自动" : String.valueOf(CameraSettings.getIso(this))));
        isoButton.setVisibility(manualSensor ? View.VISIBLE : View.GONE);
        lensButton.setText("镜头：" + CameraSettings.lensLabel(CameraSettings.getLens(this)));
        engineButton.setText("引擎："
                + (FilmRollStore.getEngine(this) == FilmRollStore.ENGINE_FOTUFILM
                ? "Fotufilm" : "SpektraLab"));
        engineButton.setVisibility(
                fotuStocks == null || fotuStocks.isEmpty() ? View.GONE : View.VISIBLE);
        if (realisticToggleButton != null) {
            realisticToggleButton.setText("拟真模式：" + (realisticMode ? "开" : "关"));
        }
    }

    private void cycleEv() {
        if (evRange == null || evStep == null) return;
        if (CameraSettings.isManual(this)) {
            Toast.makeText(getApplicationContext(), "手动曝光下没有曝光补偿。",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        final float cur = CameraSettings.getEv(this);
        float next = CameraSettings.EV_OPTIONS[0];
        for (int i = 0; i < CameraSettings.EV_OPTIONS.length; i++) {
            if (CameraSettings.EV_OPTIONS[i] == cur) {
                next = CameraSettings.EV_OPTIONS[(i + 1) % CameraSettings.EV_OPTIONS.length];
                break;
            }
        }
        // Clamp to the device range: a phone whose range is only +/-1 never
        // offers +/-2, and a stored value past the range snaps back.
        final float step = evStep.floatValue();
        final float lo = evRange.getLower() * step;
        final float hi = evRange.getUpper() * step;
        if (next < lo) next = lo;
        if (next > hi) next = hi;
        CameraSettings.setEv(this, next);
        refreshControlButtons();
        refreshPreview();
    }

    private void cycleFlash() {
        if (!hasFlash) return;
        if (CameraSettings.isManual(this)) {
            Toast.makeText(getApplicationContext(), "手动曝光下闪光灯不可用。",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        CameraSettings.setFlash(this, (CameraSettings.getFlash(this) + 1) % 3);
        refreshControlButtons();
        refreshPreview();
    }

    private void cycleWb() {
        if (awbModes == null || awbModes.length == 0) return;
        // Cycle only the modes this device actually offers.
        final int cur = CameraSettings.getWb(this);
        int at = -1;
        for (int i = 0; i < CameraSettings.WB_OPTIONS.length; i++) {
            if (CameraSettings.WB_OPTIONS[i] == cur) {
                at = i;
                break;
            }
        }
        int next = CameraSettings.WB_OPTIONS[0];
        for (int tries = 0; tries < CameraSettings.WB_OPTIONS.length; tries++) {
            final int cand = CameraSettings.WB_OPTIONS[
                    (at + 1 + tries) % CameraSettings.WB_OPTIONS.length];
            if (containsInt(awbModes, cand)) {
                next = cand;
                break;
            }
        }
        CameraSettings.setWb(this, next);
        refreshControlButtons();
        refreshPreview();
    }

    private void cycleMetering() {
        if (!canMeterRegions) return;
        if (CameraSettings.isManual(this)) {
            Toast.makeText(getApplicationContext(), "手动曝光下测光模式不可用。",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        CameraSettings.setMetering(this, (CameraSettings.getMetering(this) + 1) % 3);
        refreshControlButtons();
        refreshPreview();
    }

    private void cycleShutter() {
        if (!manualSensor || exposureRange == null) return;
        final long cur = CameraSettings.getShutterNs(this);
        long next;
        if (cur == CameraSettings.SHUTTER_AUTO) {
            // First manual speed: the available speed nearest 1/60 s, not
            // the fastest -- 1/8000 at ISO 100 would open on a black preview.
            next = nearestAvailableShutter(CameraSettings.DEFAULT_MANUAL_EXPOSURE_NS);
        } else {
            next = CameraSettings.SHUTTER_AUTO;
            boolean past = false;
            for (long option : CameraSettings.SHUTTER_OPTIONS_NS) {
                if (!past) {
                    if (option == cur) past = true;
                    continue;
                }
                if (inRange(exposureRange, option)) {
                    next = option;
                    break;
                }
            }
        }
        CameraSettings.setShutterNs(this, next);
        refreshControlButtons();
        refreshPreview();
    }

    private long nearestAvailableShutter(long targetNs) {
        long best = CameraSettings.SHUTTER_AUTO;
        long bestDiff = Long.MAX_VALUE;
        for (long option : CameraSettings.SHUTTER_OPTIONS_NS) {
            if (!inRange(exposureRange, option)) continue;
            final long diff = Math.abs(option - targetNs);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = option;
            }
        }
        return best;
    }

    private void cycleIso() {
        if (!manualSensor || isoRange == null) return;
        final int cur = CameraSettings.getIso(this);
        int next = CameraSettings.ISO_AUTO;
        if (cur == CameraSettings.ISO_AUTO) {
            next = inRangeInt(isoRange, CameraSettings.DEFAULT_MANUAL_ISO)
                    ? CameraSettings.DEFAULT_MANUAL_ISO : firstAvailableIso();
        } else {
            boolean past = false;
            for (int option : CameraSettings.ISO_OPTIONS) {
                if (!past) {
                    if (option == cur) past = true;
                    continue;
                }
                if (inRangeInt(isoRange, option)) {
                    next = option;
                    break;
                }
            }
        }
        CameraSettings.setIso(this, next);
        refreshControlButtons();
        refreshPreview();
    }

    private int firstAvailableIso() {
        for (int option : CameraSettings.ISO_OPTIONS) {
            if (inRangeInt(isoRange, option)) return option;
        }
        return CameraSettings.ISO_AUTO;
    }

    private void cycleLens() {
        final String cur = CameraSettings.getLens(this);
        final String next = CameraSettings.LENS_WIDE.equals(cur) ? CameraSettings.LENS_MAIN
                : CameraSettings.LENS_MAIN.equals(cur) ? CameraSettings.LENS_TELE
                : CameraSettings.LENS_WIDE;
        final String nextId = cameraIdForLens(next);
        final String curId = chosenCameraId();
        CameraSettings.setLens(this, next);
        if (nextId != null && nextId.equals(curId)) {
            // Same physical camera (a single-lens phone, or wide == main):
            // only the zoom crop can change (tele on the main camera).
            zoomFactor = chosenZoom();
            refreshControlButtons();
            if (zoomFactor > 1.01f) refreshPreview();
            return;
        }
        if (nextId == null) {
            Toast.makeText(getApplicationContext(), "这台设备没有摄像头。",
                    Toast.LENGTH_LONG).show();
            return;
        }
        closeCamera();
        resolveLensesAndCaps();
        zoomFactor = chosenZoom();
        refreshControlButtons();
        startCamera();
    }

    /** Switch the render engine. The film follows: each engine keeps its
     *  own last film, so switching back restores the other engine's film
     *  instead of resetting it to the default. */
    private void switchEngine() {
        if (fotuStocks == null || fotuStocks.isEmpty()) {
            Toast.makeText(getApplicationContext(), "这台设备没有 Fotufilm 胶片。",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        final int cur = FilmRollStore.getEngine(this);
        final int next = cur == FilmRollStore.ENGINE_FOTUFILM
                ? FilmRollStore.ENGINE_SPEKTRALAB : FilmRollStore.ENGINE_FOTUFILM;
        FilmRollStore.setEngine(this, next);
        selectedFilm = FilmRollStore.getActiveFilmPreset(this, fotuFallback());
        selectedPaper = FilmPresets.byFilm(selectedFilm).printStock;
        Toast.makeText(getApplicationContext(), "引擎："
                + (next == FilmRollStore.ENGINE_FOTUFILM ? "Fotufilm" : "SpektraLab"),
                Toast.LENGTH_SHORT).show();
        refreshControlButtons();
        refreshRollUi();
    }

    // ------------------------------------------------------------------
    // Detail pass: lens resolution, capability caps, and the shared
    // capture-request builder.
    // ------------------------------------------------------------------

    /** The camera id for a lens bucket (wide / main / tele), or null when
     *  no rear camera was found at all. */
    private String cameraIdForLens(String lens) {
        if (CameraSettings.LENS_WIDE.equals(lens)) return wideId != null ? wideId : mainId;
        if (CameraSettings.LENS_TELE.equals(lens)) return teleId != null ? teleId : mainId;
        return mainId;
    }

    private String chosenCameraId() {
        return cameraIdForLens(CameraSettings.getLens(this));
    }

    /** The digital zoom for the stored lens: 1 unless tele has no distinct
     *  camera, in which case it is the tele/main focal ratio, clamped to
     *  the device's max digital zoom. */
    private float chosenZoom() {
        if (CameraSettings.LENS_TELE.equals(CameraSettings.getLens(this))
                && teleId != null && teleId.equals(mainId) && teleZoom > 1f) {
            return Math.min(teleZoom, maxZoom);
        }
        return 1f;
    }

    /** Resolve the three rear lenses and read the chosen camera's caps,
     *  without opening the camera. Called once in onCreate (so the control
     *  buttons are correct from the first frame) and again on every lens
     *  switch. The main lens is the CDD primary rear camera (lowest
     *  numeric rear id); wide and tele are the rear cameras with the
     *  smallest / largest 35 mm equivalent focal length (diagonal crop
     *  factor). A logical multi-camera reports every physical focal
     *  length at once, so its widest focal is its wide and its longest
     *  focal is its tele -- and when tele has no camera of its own, the
     *  zoom ratio carries it instead. */
    private void resolveLensesAndCaps() {
        try {
            final CameraManager manager =
                    (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            final String[] ids = manager.getCameraIdList();
            String firstId = null;
            String main = null;
            int mainNum = Integer.MAX_VALUE;
            final java.util.Map<String, Float> widestEquiv = new java.util.HashMap<>();
            final java.util.Map<String, Float> longestEquiv = new java.util.HashMap<>();
            for (String id : ids) {
                if (firstId == null) firstId = id;
                final CameraCharacteristics c = manager.getCameraCharacteristics(id);
                final Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing == null
                        || facing != CameraCharacteristics.LENS_FACING_BACK) continue;
                final int num = parseCameraId(id);
                if (main == null || num < mainNum) {
                    main = id;
                    mainNum = num;
                }
                final float[] focals = c.get(
                        CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
                final android.util.SizeF sensor = c.get(
                        CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
                if (focals == null || focals.length == 0 || sensor == null
                        || sensor.getWidth() <= 0 || sensor.getHeight() <= 0) continue;
                final float crop = 43.27f
                        / (float) Math.hypot(sensor.getWidth(), sensor.getHeight());
                float lo = Float.MAX_VALUE;
                float hi = 0f;
                for (float f : focals) {
                    final float equiv = f * crop;
                    if (equiv < lo) lo = equiv;
                    if (equiv > hi) hi = equiv;
                }
                widestEquiv.put(id, lo);
                longestEquiv.put(id, hi);
            }
            mainId = main != null ? main : firstId;
            wideId = mainId;
            teleId = mainId;
            teleZoom = 1f;
            float wideEquiv = widestEquiv.containsKey(mainId)
                    ? widestEquiv.get(mainId) : Float.MAX_VALUE;
            float teleEquiv = longestEquiv.containsKey(mainId)
                    ? longestEquiv.get(mainId) : 0f;
            for (String id : widestEquiv.keySet()) {
                if (widestEquiv.get(id) < wideEquiv) {
                    wideEquiv = widestEquiv.get(id);
                    wideId = id;
                }
            }
            for (String id : longestEquiv.keySet()) {
                if (longestEquiv.get(id) > teleEquiv) {
                    teleEquiv = longestEquiv.get(id);
                    teleId = id;
                }
            }
            if (teleId != null && teleId.equals(mainId) && teleEquiv > 0f) {
                final Float mainWide = widestEquiv.get(mainId);
                if (mainWide != null && mainWide > 0f && teleEquiv > mainWide) {
                    teleZoom = teleEquiv / mainWide;
                }
            }
            readCaps(manager, chosenCameraId());
        } catch (Throwable ignored) {
            // The open path reports the same failure loudly; here the
            // buttons just stay in their defaults (caps null = hidden).
            mainId = null;
            wideId = null;
            teleId = null;
        }
    }

    /** Read the chosen camera's capability caps. Anything unknown stays
     *  null / false, and refreshControlButtons hides the control that
     *  needs it -- a phone that cannot do something never offers it. */
    private void readCaps(CameraManager manager, String cameraId) {
        evRange = null;
        evStep = null;
        hasFlash = false;
        awbModes = null;
        canMeterRegions = false;
        activeArray = null;
        manualSensor = false;
        exposureRange = null;
        isoRange = null;
        maxZoom = 1f;
        if (manager == null || cameraId == null) return;
        try {
            final CameraCharacteristics c = manager.getCameraCharacteristics(cameraId);
            evRange = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
            evStep = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
            final Boolean flash = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            hasFlash = flash != null && flash;
            awbModes = c.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES);
            final Integer maxRegions = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE);
            canMeterRegions = maxRegions != null && maxRegions >= 1;
            activeArray = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            final int[] caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
            if (caps != null) {
                for (int cap : caps) {
                    if (cap == CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) {
                        manualSensor = true;
                    }
                }
            }
            exposureRange = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
            isoRange = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
            final Float zoom = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
            if (zoom != null && zoom > 1f) maxZoom = zoom;
        } catch (Throwable ignored) {
            // Caps stay null/false; the buttons hide themselves.
        }
    }

    /** One place that turns the stored settings into a capture request.
     *  Used by the preview repeating request and by the still capture, so
     *  what the user sees is what the still gets. */
    private void applyCaptureSettings(CaptureRequest.Builder b) {
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
        final int af = continuousPictureAfMode();
        if (af >= 0) b.set(CaptureRequest.CONTROL_AF_MODE, af);
        if (zoomFactor > 1.01f && activeArray != null) {
            b.set(CaptureRequest.SCALER_CROP_REGION, cropRect(zoomFactor));
        }
        final long shutterNs = CameraSettings.getShutterNs(this);
        final int iso = CameraSettings.getIso(this);
        final boolean manual = manualSensor
                && (shutterNs != CameraSettings.SHUTTER_AUTO
                || iso != CameraSettings.ISO_AUTO);
        if (manual) {
            // Manual exposure: AE off, both halves sent explicitly. The
            // flash is an AE feature and stays off here (the button reads
            // "手动"). The frame duration must cover the exposure, and
            // never go below the sensor's minimum for this preview size.
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF);
            final long exposure = shutterNs != CameraSettings.SHUTTER_AUTO
                    ? shutterNs : CameraSettings.DEFAULT_MANUAL_EXPOSURE_NS;
            final int sensitivity = iso != CameraSettings.ISO_AUTO
                    ? iso : CameraSettings.DEFAULT_MANUAL_ISO;
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposure);
            b.set(CaptureRequest.SENSOR_SENSITIVITY, sensitivity);
            b.set(CaptureRequest.SENSOR_FRAME_DURATION,
                    Math.max(exposure, minFrameDurationNs));
        } else {
            // Auto exposure: the AE mode carries the flash choice. A stored
            // flash choice on a flash-less device is ignored, not sent.
            final int flash = hasFlash ? CameraSettings.getFlash(this) : CameraSettings.FLASH_OFF;
            final int aeMode;
            if (flash == CameraSettings.FLASH_ON) {
                aeMode = CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH;
            } else if (flash == CameraSettings.FLASH_AUTO) {
                aeMode = CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH;
            } else {
                aeMode = CameraMetadata.CONTROL_AE_MODE_ON;
            }
            b.set(CaptureRequest.CONTROL_AE_MODE, aeMode);
            final float ev = CameraSettings.getEv(this);
            if (evRange != null && evStep != null && ev != 0f) {
                final int steps = Math.round(ev / evStep.floatValue());
                final int clamped = Math.max(evRange.getLower(),
                        Math.min(evRange.getUpper(), steps));
                b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, clamped);
            }
            if (canMeterRegions && activeArray != null) {
                final MeteringRectangle[] regions =
                        meteringRegions(CameraSettings.getMetering(this));
                if (regions != null) b.set(CaptureRequest.CONTROL_AE_REGIONS, regions);
            }
        }
        // White balance is independent of AE: it applies in manual too.
        final int wb = CameraSettings.getWb(this);
        if (awbModes != null && containsInt(awbModes, wb)) {
            b.set(CaptureRequest.CONTROL_AWB_MODE, wb);
        }
    }

    /** The centre crop for a digital zoom factor, in active-array
     *  coordinates. Width and height are aligned to 2 (some sensors
     *  reject odd crop edges). */
    private Rect cropRect(float zoom) {
        final Rect a = activeArray;
        final int w = (int) (a.width() / zoom);
        final int h = (int) (a.height() / zoom);
        final int cw = Math.max(2, w & ~1);
        final int ch = Math.max(2, h & ~1);
        final int left = a.left + (a.width() - cw) / 2;
        final int top = a.top + (a.height() - ch) / 2;
        return new Rect(left, top, left + cw, top + ch);
    }

    /** The AE metering rectangle for a metering mode, in active-array
     *  coordinates. Matrix is null (no override -- the device's own
     *  full-frame metering). Centre is the middle 50%, spot the middle
     *  10%, both at full weight. */
    private MeteringRectangle[] meteringRegions(int mode) {
        if (mode == CameraSettings.METERING_MATRIX) return null;
        final Rect a = activeArray;
        final float frac = mode == CameraSettings.METERING_SPOT ? 0.10f : 0.50f;
        final int w = (int) (a.width() * frac);
        final int h = (int) (a.height() * frac);
        final int left = a.left + (a.width() - w) / 2;
        final int top = a.top + (a.height() - h) / 2;
        return new MeteringRectangle[]{
                new MeteringRectangle(new Rect(left, top, left + w, top + h), 1000)};
    }

    /** Re-issue the preview repeating request with the current settings
     *  (after a control changes). A no-op until the session exists, and a
     *  failed re-issue leaves the old repeating request running -- the
     *  still capture applies the same settings, so the photo is right
     *  even if the preview lags one change behind. */
    private void refreshPreview() {
        if (captureSession == null || previewSurface == null || cameraDevice == null) return;
        try {
            captureSession.setRepeatingRequest(
                    buildPreviewRequest(previewSurface), null, cameraHandler);
        } catch (Throwable ignored) {
        }
    }

    private static boolean containsInt(int[] arr, int v) {
        if (arr == null) return false;
        for (int x : arr) if (x == v) return true;
        return false;
    }

    private static boolean inRange(Range<Long> r, long v) {
        return r != null && v >= r.getLower() && v <= r.getUpper();
    }

    private static boolean inRangeInt(Range<Integer> r, int v) {
        return r != null && v >= r.getLower() && v <= r.getUpper();
    }

    /** Phase 2: early cut, with a second confirmation. */
    private void confirmCut() {
        if (currentRoll == null) return;
        final String rollId = currentRoll.rollId;
        final int shot = currentRoll.currentCount;
        final int left = currentRoll.size - shot;
        new AlertDialog.Builder(this)
                .setTitle("提前剪片")
                .setMessage("已拍 " + shot + " 张，剩余 " + left + " 张作废。剪片后本卷进入待冲洗，不能再拍。")
                .setPositiveButton("确认剪片", (dialog, which) -> {
                    try {
                        FilmRollStore.cutRoll(CameraActivity.this, rollId);
                        Toast.makeText(getApplicationContext(), "已剪片，去胶卷页冲洗。",
                                Toast.LENGTH_SHORT).show();
                        refreshRollUi();
                    } catch (Throwable t) {
                        Toast.makeText(getApplicationContext(), "剪片失败：" + t.getMessage(),
                                Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** Phase 2: the blind-shot feedback -- a buzz and a shutter click. */
    private void playShutterFeedback() {
        try {
            final Vibrator vibrator =
                    (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator != null && vibrator.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createOneShot(
                            50, VibrationEffect.DEFAULT_AMPLITUDE));
                } else {
                    vibrator.vibrate(50);
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (shutterSound != null) shutterSound.play(MediaActionSound.SHUTTER_CLICK);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ camera

    private final TextureView.SurfaceTextureListener textureListener =
            new TextureView.SurfaceTextureListener() {
                @Override
                public void onSurfaceTextureAvailable(SurfaceTexture surface,
                                                      int width, int height) {
                    if (permissionGranted) startCamera();
                }

                @Override
                public void onSurfaceTextureSizeChanged(SurfaceTexture surface,
                                                        int width, int height) {
                    // Nothing to do: AutoFitTextureView keeps its own aspect
                    // ratio, and the preview size is set in createSession.
                }

                @Override
                public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                    return true;
                }

                @Override
                public void onSurfaceTextureUpdated(SurfaceTexture surface) {
                }
            };

    private void startCameraWhenReady() {
        if (previewView.isAvailable()) {
            startCamera();
        } else {
            previewView.setSurfaceTextureListener(textureListener);
        }
    }

    private void startCameraThread() {
        if (cameraThread != null) return;
        cameraThread = new HandlerThread("phase1-camera");
        cameraThread.start();
        cameraHandler = new Handler(cameraThread.getLooper());
    }

    private void stopCameraThread() {
        if (cameraThread == null) return;
        cameraThread.quitSafely();
        if (Thread.currentThread() != cameraThread) {
            try {
                cameraThread.join(1000);
            } catch (InterruptedException ignored) {
            }
        }
        cameraThread = null;
        cameraHandler = null;
    }

    // Camera IDs are normally numeric ("0", "1", ...). A non-numeric id
    // sorts last, so list order decides among such cameras. A blank final
    // cannot be assigned in both a try and its catch (javac: "variable
    // might already have been assigned"), hence the helper.
    private static int parseCameraId(String id) {
        try {
            return Integer.parseInt(id);
        } catch (NumberFormatException e) {
            return Integer.MAX_VALUE;
        }
    }

    private void startCamera() {
        if (cameraDevice != null || cameraOpening || !permissionGranted) return;
        refreshControlButtons();
        startCameraThread();
        try {
            final CameraManager manager =
                    (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            // Detail pass: the lens was resolved in resolveLensesAndCaps
            // (onCreate, and again on every lens switch). This only picks
            // the resolved id for the stored bucket -- the CDD primary rear
            // camera (lowest numeric rear id) is still the main lens, and
            // wide / tele are the rear cameras with the smallest / largest
            // 35 mm equivalent focal length (see resolveLensesAndCaps).
            final String cameraId = chosenCameraId();
            if (cameraId == null) {
                showErrorAndFinish("这台设备没有摄像头。");
                return;
            }
            zoomFactor = chosenZoom();
            characteristics = manager.getCameraCharacteristics(cameraId);
            final Integer sensor =
                    characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensorOrientation = sensor == null ? 0 : sensor;
            final StreamConfigurationMap map = characteristics.get(
                    CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map == null) {
                showErrorAndFinish("这台设备没有可用的相机输出。");
                return;
            }
            captureRaw = supportsRaw(characteristics);
            final int format = captureRaw ? ImageFormat.RAW_SENSOR : ImageFormat.JPEG;
            final Size captureSize = largestSize(map.getOutputSizes(format));
            if (captureSize == null) {
                showErrorAndFinish("这台设备不支持拍摄"
                        + (captureRaw ? " RAW" : " JPEG") + "。");
                return;
            }
            previewSize = pickPreviewSize(
                    map.getOutputSizes(SurfaceTexture.class));
            // Detail pass: the shortest frame the sensor can do at this
            // preview size -- the manual-exposure frame duration never goes
            // below it (see applyCaptureSettings).
            minFrameDurationNs = 33_333_333L;
            try {
                if (previewSize != null) {
                    final long min = map.getOutputMinFrameDuration(
                            SurfaceTexture.class, previewSize);
                    if (min > 0) minFrameDurationNs = min;
                }
            } catch (Throwable ignored) {
            }
            captureReader = ImageReader.newInstance(
                    captureSize.getWidth(), captureSize.getHeight(), format, 2);
            captureReader.setOnImageAvailableListener(readerListener, cameraHandler);
            cameraOpening = true;
            manager.openCamera(cameraId, deviceCallback, cameraHandler);
        } catch (CameraAccessException e) {
            cameraOpening = false;
            showErrorAndFinish("相机打不开：" + e.getMessage());
        } catch (Throwable t) {
            cameraOpening = false;
            showErrorAndFinish("相机出错：" + t.getMessage());
        }
    }

    private static boolean supportsRaw(CameraCharacteristics c) {
        final int[] caps =
                c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        if (caps == null) return false;
        for (int cap : caps) {
            if (cap == CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW) return true;
        }
        return false;
    }

    private static Size largestSize(Size[] sizes) {
        if (sizes == null || sizes.length == 0) return null;
        Size best = sizes[0];
        for (Size s : sizes) {
            if ((long) s.getWidth() * s.getHeight()
                    > (long) best.getWidth() * best.getHeight()) best = s;
        }
        return best;
    }

    /** The largest preview whose long edge fits 1920 px, so the preview stays
     *  light; the smallest available when nothing fits the cap. */
    private static Size pickPreviewSize(Size[] sizes) {
        if (sizes == null || sizes.length == 0) return null;
        Size best = null;
        for (Size s : sizes) {
            final int edge = Math.max(s.getWidth(), s.getHeight());
            if (edge <= 1920 && (best == null
                    || (long) s.getWidth() * s.getHeight()
                    > (long) best.getWidth() * best.getHeight())) best = s;
        }
        if (best != null) return best;
        best = sizes[0];
        for (Size s : sizes) {
            if ((long) s.getWidth() * s.getHeight()
                    < (long) best.getWidth() * best.getHeight()) best = s;
        }
        return best;
    }

    private final CameraDevice.StateCallback deviceCallback =
            new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    cameraOpening = false;
                    cameraDevice = camera;
                    createSession();
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    cameraOpening = false;
                    closeCamera();
                    showErrorAndFinish("相机已断开。");
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    cameraOpening = false;
                    closeCamera();
                    showErrorAndFinish("相机出错（" + error + "）。");
                }
            };

    private void createSession() {
        try {
            final SurfaceTexture texture = previewView.getSurfaceTexture();
            if (texture == null || cameraDevice == null) return;
            if (previewSize != null) {
                texture.setDefaultBufferSize(
                        previewSize.getWidth(), previewSize.getHeight());
                // Phase 2: the view sizes itself to the buffer's aspect
                // (no fullscreen stretch, no transform matrix).
                previewView.setAspectRatio(
                        previewSize.getWidth(), previewSize.getHeight());
            }
            previewSurface = new Surface(texture);
            final List<Surface> targets = new ArrayList<>();
            targets.add(previewSurface);
            targets.add(captureReader.getSurface());
            cameraDevice.createCaptureSession(targets,
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession session) {
                            captureSession = session;
                            startPreview(previewSurface);
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession session) {
                            showErrorAndFinish("相机预览配置失败。");
                        }
                    }, cameraHandler);
        } catch (CameraAccessException e) {
            showErrorAndFinish("相机打不开：" + e.getMessage());
        }
    }

    private void startPreview(Surface previewSurface) {
        try {
            captureSession.setRepeatingRequest(
                    buildPreviewRequest(previewSurface), null, cameraHandler);
        } catch (CameraAccessException e) {
            showErrorAndFinish("相机预览启动失败：" + e.getMessage());
        }
    }

    /** Detail pass: the preview request, built from the stored settings
     *  (see applyCaptureSettings) so the preview shows the exposure the
     *  still will get. */
    private CaptureRequest buildPreviewRequest(Surface previewSurface)
            throws CameraAccessException {
        final CaptureRequest.Builder builder = cameraDevice.createCaptureRequest(
                CameraDevice.TEMPLATE_PREVIEW);
        builder.addTarget(previewSurface);
        applyCaptureSettings(builder);
        return builder.build();
    }

    private int continuousPictureAfMode() {
        if (characteristics == null) return -1;
        final int[] modes =
                characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
        if (modes == null) return -1;
        for (int m : modes) {
            if (m == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) return m;
        }
        for (int m : modes) {
            if (m == CaptureRequest.CONTROL_AF_MODE_AUTO) return m;
        }
        return -1;
    }

    private void closeCamera() {
        cameraOpening = false;
        if (captureSession != null) {
            try {
                captureSession.close();
            } catch (Throwable ignored) {
            }
            captureSession = null;
        }
        if (previewSurface != null) {
            try {
                previewSurface.release();
            } catch (Throwable ignored) {
            }
            previewSurface = null;
        }
        if (cameraDevice != null) {
            try {
                cameraDevice.close();
            } catch (Throwable ignored) {
            }
            cameraDevice = null;
        }
        if (captureReader != null) {
            try {
                captureReader.close();
            } catch (Throwable ignored) {
            }
            captureReader = null;
        }
        if (pendingRawImage != null) {
            try {
                pendingRawImage.close();
            } catch (Throwable ignored) {
            }
            pendingRawImage = null;
        }
        pendingResult = null;
        stopCameraThread();
    }

    // ------------------------------------------------------------------ capture

    private void takePicture() {
        // Snapshot the session: closeCamera on another thread can null the
        // field between the check and the call; a closed session throws and
        // is reported, a null dereference would not be.
        final CameraCaptureSession session = captureSession;
        if (rendering || cameraDevice == null
                || session == null || captureReader == null) return;
        rendering = true;
        shutterButton.setEnabled(false);
        setStatus("拍摄中…");
        try {
            // Phase 2: where the still goes. In realistic mode it goes to
            // the roll's private directory -- never the album, never the
            // cache, because the original must survive until developing.
            // In normal mode it is a cache scratch file, as in Phase 1.
            if (realisticMode) {
                if (currentRoll == null
                        || !FilmRollStore.STATUS_SHOOTING.equals(currentRoll.status)) {
                    reportCaptureFailure("本卷不在拍摄中，去胶卷页看看。");
                    return;
                }
                if (currentRoll.currentCount >= currentRoll.size) {
                    reportCaptureFailure("本卷已拍满，去胶卷页冲洗。");
                    return;
                }
                final File dir = FilmRollStore.rollDir(this, currentRoll.rollId);
                if (!dir.exists() && !dir.mkdirs()) {
                    reportCaptureFailure("胶卷目录建不出来。");
                    return;
                }
                captureTarget = new File(dir, "frame-" + currentRoll.currentCount
                        + (captureRaw ? ".dng" : ".jpg"));
            } else {
                captureTarget = new File(getCacheDir(),
                        "phase1-capture-" + System.currentTimeMillis()
                        + (captureRaw ? ".dng" : ".jpg"));
            }
            final CaptureRequest.Builder builder = cameraDevice.createCaptureRequest(
                    CameraDevice.TEMPLATE_STILL_CAPTURE);
            builder.addTarget(captureReader.getSurface());
            // Detail pass: the still uses the same settings as the preview
            // (exposure, flash, white balance, metering, manual, zoom), so
            // what the user sees is what the still gets.
            applyCaptureSettings(builder);
            if (!captureRaw) {
                builder.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation());
            }
            session.capture(builder.build(), stillCallback, cameraHandler);
        } catch (CameraAccessException e) {
            reportCaptureFailure("拍摄失败：" + e.getMessage());
        } catch (Throwable t) {
            reportCaptureFailure("拍摄失败：" + t.getMessage());
        }
    }

    private int jpegOrientation() {
        final int rotation = getWindowManager().getDefaultDisplay().getRotation();
        return (ORIENTATIONS.get(rotation) + sensorOrientation + 270) % 360;
    }

    private final CameraCaptureSession.CaptureCallback stillCallback =
            new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureCompleted(CameraCaptureSession session,
                                               CaptureRequest request,
                                               TotalCaptureResult result) {
                    pendingResult = result;
                    if (pendingRawImage != null) {
                        final Image image = pendingRawImage;
                        pendingRawImage = null;
                        writeDng(image, result);
                    }
                }

                @Override
                public void onCaptureFailed(CameraCaptureSession session,
                                            CaptureRequest request,
                                            CaptureFailure failure) {
                    reportCaptureFailure("拍摄失败（" + failure.getReason() + "）。");
                }
            };

    private final ImageReader.OnImageAvailableListener readerListener =
            new ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(ImageReader reader) {
                    final Image image = reader.acquireLatestImage();
                    if (image == null) return;
                    if (captureRaw) {
                        if (pendingResult != null) {
                            final TotalCaptureResult result = pendingResult;
                            pendingResult = null;
                            writeDng(image, result);
                        } else {
                            // The capture result has not arrived yet; hold
                            // the frame until it does (see stillCallback).
                            if (pendingRawImage != null) pendingRawImage.close();
                            pendingRawImage = image;
                        }
                    } else {
                        writeJpeg(image);
                    }
                }
            };

    private void writeDng(Image image, TotalCaptureResult result) {
        final File out = captureTarget != null ? captureTarget : new File(getCacheDir(),
                "phase1-capture-" + System.currentTimeMillis() + ".dng");
        DngCreator creator = null;
        try {
            creator = new DngCreator(characteristics, result);
            try (OutputStream os = new FileOutputStream(out)) {
                creator.writeImage(os, image);
            }
            onCaptured(out);
        } catch (Throwable t) {
            out.delete();
            reportCaptureFailure("DNG 保存失败：" + t.getMessage());
        } finally {
            image.close();
            if (creator != null) creator.close();
        }
    }

    private void writeJpeg(Image image) {
        final File out = captureTarget != null ? captureTarget : new File(getCacheDir(),
                "phase1-capture-" + System.currentTimeMillis() + ".jpg");
        try {
            final ByteBuffer buffer = image.getPlanes()[0].getBuffer();
            final byte[] bytes = new byte[buffer.remaining()];
            buffer.get(bytes);
            try (OutputStream os = new FileOutputStream(out)) {
                os.write(bytes);
            }
            onCaptured(out);
        } catch (Throwable t) {
            out.delete();
            reportCaptureFailure("JPEG 保存失败：" + t.getMessage());
        } finally {
            image.close();
        }
    }

    private void onCaptured(final File capture) {
        if (realisticMode) {
            // Blind shooting: record the frame, buzz + click, and stop.
            // No render, no album, no preview popup -- the original stays
            // in the roll's private directory until developing.
            try {
                FilmRollStore.recordShot(this, capture.getAbsolutePath());
                playShutterFeedback();
                runOnUiThread(() -> {
                    rendering = false;
                    shutterButton.setEnabled(true);
                    refreshRollUi();
                });
            } catch (Throwable t) {
                // The original is on disk but unrecorded: delete it so a
                // half-recorded frame never surfaces later.
                capture.delete();
                reportCaptureFailure("保存失败：" + t.getMessage());
            }
            return;
        }
        runOnUiThread(() -> setStatus("渲染中…"));
        new Thread(() -> {
            try {
                final Uri finished = FilmRenderService.render(
                        CameraActivity.this, capture.getAbsolutePath(),
                        selectedFilm, selectedPaper);
                capture.delete();
                runOnUiThread(() -> {
                    Toast.makeText(getApplicationContext(),
                            "成片已保存到相册", Toast.LENGTH_LONG).show();
                    // Phase 2 linkage: hand the finished photo back so the
                    // home editor opens it instead of showing the old frame.
                    final Intent result = new Intent();
                    result.putExtra(EXTRA_FINISHED_URI, finished.toString());
                    setResult(RESULT_OK, result);
                    finish();
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    setStatus("渲染失败：" + t.getMessage());
                    Toast.makeText(getApplicationContext(),
                            "渲染失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
                    rendering = false;
                    shutterButton.setEnabled(true);
                });
            }
        }, "phase1-render").start();
    }

    private void reportCaptureFailure(final String message) {
        runOnUiThread(() -> {
            setStatus(message);
            Toast.makeText(getApplicationContext(), message, Toast.LENGTH_LONG).show();
            rendering = false;
            shutterButton.setEnabled(true);
        });
    }

    private void showErrorAndFinish(final String message) {
        runOnUiThread(() -> {
            Toast.makeText(getApplicationContext(), message, Toast.LENGTH_LONG).show();
            finish();
        });
    }
}
