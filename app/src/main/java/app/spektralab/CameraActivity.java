package app.spektralab;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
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
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import app.spektralab.engine.FotuFilm;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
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

    /** Phase 3: the tactile hardware deck. The old click-to-cycle buttons
     *  (film/roll/cut row + the scrolling controls row) are gone; the page
     *  is now a top bar, a viewfinder, an EV dial, and a three-segment
     *  bottom deck, all drawn as hardware. */
    private ShutterButtonView shutterButton;
    private RollStatusView rollStatusView;
    private FilmCartridgeView cartridgeView;
    private FilmDrawerView filmDrawer;
    private EvDialView evDial;
    private SlideSwitchView flashSwitch;
    private SlideSwitchView engineSwitch;
    private SlideSwitchView lensStrip;
    private CameraOverlayView overlayView;
    private android.widget.Button settingsButton;
    private android.widget.ScrollView settingsPanel;
    private LinearLayout settingsContent;
    private LinearLayout themeButtonRow;
    private LinearLayout chassisButtonRow;
    private View rootView;
    private LinearLayout deckView;
    private boolean resumed = false;
    /** Settings-panel controls, kept so syncSettingsPanel can update them
     *  without rebuilding the panel. */
    private SlideSwitchView gridSwitch;
    private SlideSwitchView levelSwitch;
    private SlideSwitchView realisticSwitch;
    private SlideSwitchView fastCaptureSwitch;
    private SlideSwitchView meteringSwitch;
    private LinearLayout wbChipRow;
    private LinearLayout shutterChipRow;
    private LinearLayout isoChipRow;
    private boolean settingsBuilt = false;
    private String chipCapsSignature = "";

    private CameraSkin skin;

    private boolean realisticMode = false;
    private volatile FilmRollStore.FilmRoll currentRoll;
    private volatile File captureTarget;
    private String selectedFilm;
    private String selectedPaper;
    private MediaActionSound shutterSound;

    /** Detail pass: device capability caps, read once per open (see
     *  readCaps). Every control checks its cap before acting, so a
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
    /** Phase 3: the active engine's films as boxes, for the cartridge
     *  window and the drawer. Rebuilt when the engine changes. */
    private List<FilmBoxArt.FilmInfo> filmInfos;
    /** Phase 3: the Uri the roll window's thumbnail currently shows, so a
     *  refresh does not reload the same bitmap. */
    private String lastThumbUri;

    /** Phase 3: the level indicator's sensor. Registered while the page
     *  is resumed and the level is enabled; the overlay smooths the roll
     *  itself. */
    private SensorManager sensorManager;
    private Sensor accelerometer;
    private final SensorEventListener levelListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (overlayView == null) return;
            final float x = event.values[0];
            final float y = event.values[1];
            overlayView.setRoll((float) Math.toDegrees(Math.atan2(x, y)));
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {
        }
    };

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
        // Phase 3: the skin loads before the UI is built, so every view
        // is born in the right theme and chassis.
        skin = CameraSkin.load(this);
        buildUi();
        // Phase 3: the level indicator's sensor, if the device has one.
        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager != null) {
            accelerometer = sensorManager.getDefaultSensor(
                    Sensor.TYPE_ACCELEROMETER);
        }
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
        syncAllControls();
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
        resumed = true;
        if (permissionGranted && !rendering && cameraDevice == null) {
            startCameraWhenReady();
        }
        syncAllControls();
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
        resumed = false;
        updateLevelSensor();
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

    // ------------------------------------------------------------------ UI

    /** Phase 3: the tactile camera page -- top bar, viewfinder, EV dial,
     *  three-segment bottom deck. The old click-to-cycle rows are gone:
     *  flash and engine are slide switches, exposure is a dial, the film
     *  is a cartridge window, the shutter is a physical key. */
    private void buildUi() {
        final FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(skin.body);
        rootView = root;

        final LinearLayout mainCol = new LinearLayout(this);
        mainCol.setOrientation(LinearLayout.VERTICAL);
        root.addView(mainCol, new FrameLayout.LayoutParams(-1, -1));

        // --- top bar: flash switch | engine toggle | settings ---
        final LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(12), dp(8), dp(12), dp(8));
        flashSwitch = new SlideSwitchView(this,
                new String[]{"关", "自动", "开"}, false);
        flashSwitch.setSkin(skin);
        flashSwitch.setOnPositionChangeListener(pos -> setFlash(pos));
        topBar.addView(flashSwitch, new LinearLayout.LayoutParams(
                dp(132), dp(36)));
        engineSwitch = new SlideSwitchView(this,
                new String[]{"SpektraLab", "Fotufilm"}, false);
        engineSwitch.setSkin(skin);
        engineSwitch.setOnPositionChangeListener(pos -> setEngine(
                pos == 1 ? FilmRollStore.ENGINE_FOTUFILM
                        : FilmRollStore.ENGINE_SPEKTRALAB));
        final LinearLayout.LayoutParams engineLp =
                new LinearLayout.LayoutParams(0, dp(36), 1f);
        engineLp.setMargins(dp(10), 0, dp(10), 0);
        topBar.addView(engineSwitch, engineLp);
        settingsButton = hardwareButton("设置");
        settingsButton.setOnClickListener(v -> toggleSettingsPanel());
        topBar.addView(settingsButton, new LinearLayout.LayoutParams(
                dp(64), dp(36)));
        mainCol.addView(topBar, new LinearLayout.LayoutParams(-1, dp(52)));

        // --- viewfinder: live preview + guides/level overlay + lens strip ---
        final FrameLayout finderFrame = new FrameLayout(this);
        // Phase 2: the view sizes itself to the preview buffer's aspect
        // ratio and centres itself -- no more forced-fullscreen stretch.
        // (The Phase 1 transform matrix is gone: it did nothing in
        // portrait, which is why build #20 still looked squashed.)
        previewView = new AutoFitTextureView(this);
        previewView.setLayoutParams(new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        finderFrame.addView(previewView);
        overlayView = new CameraOverlayView(this);
        overlayView.setSkin(skin);
        overlayView.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        finderFrame.addView(overlayView);
        // The lens strip (reference image 1's 3x / 2x / 1x / 0.6x rail):
        // a vertical slide switch on the viewfinder's right edge.
        lensStrip = new SlideSwitchView(this,
                new String[]{"广", "主", "长"}, true);
        lensStrip.setSkin(skin);
        lensStrip.setOnPositionChangeListener(pos -> setLens(
                pos == 0 ? CameraSettings.LENS_WIDE
                        : pos == 2 ? CameraSettings.LENS_TELE
                        : CameraSettings.LENS_MAIN));
        final FrameLayout.LayoutParams lensLp = new FrameLayout.LayoutParams(
                dp(52), dp(180), Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        lensLp.rightMargin = dp(8);
        finderFrame.addView(lensStrip, lensLp);
        mainCol.addView(finderFrame, new LinearLayout.LayoutParams(-1, 0, 1f));

        // --- status strip (thin, under the viewfinder) ---
        statusText = new TextView(this);
        statusText.setText("取景中");
        statusText.setTextColor(skin.textDim);
        statusText.setTextSize(12);
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(0, dp(2), 0, dp(2));
        mainCol.addView(statusText, new LinearLayout.LayoutParams(-1, -2));

        // --- EV dial: the toothed cylinder + readout + fixed scale ---
        evDial = new EvDialView(this);
        evDial.setSkin(skin);
        evDial.setOnEvChangeListener(ev -> setEv(ev));
        mainCol.addView(evDial, new LinearLayout.LayoutParams(-1, dp(108)));

        // --- bottom deck: roll window | physical shutter | film cartridge ---
        final View divider = new View(this);
        divider.setBackgroundColor(skin.groove);
        mainCol.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
        final LinearLayout deck = new LinearLayout(this);
        deck.setOrientation(LinearLayout.HORIZONTAL);
        deck.setGravity(Gravity.CENTER_VERTICAL);
        deck.setBackgroundColor(skin.panel);
        deck.setPadding(dp(16), dp(10), dp(16), dp(10));
        deckView = deck;
        rollStatusView = new RollStatusView(this);
        rollStatusView.setSkin(skin);
        rollStatusView.setOnClickListener(v -> onRollStatusClicked());
        deck.addView(rollStatusView, new LinearLayout.LayoutParams(
                dp(64), dp(64)));
        shutterButton = new ShutterButtonView(this);
        shutterButton.setSkin(skin);
        shutterButton.setOnShutterListener(() -> takePicture());
        final LinearLayout.LayoutParams shutterLp =
                new LinearLayout.LayoutParams(0, dp(64), 1f);
        shutterLp.setMargins(dp(12), 0, dp(12), 0);
        // The shutter's own size depends on the chassis (capsule 120x64,
        // toy circle 76x76); applySkin fixes the params, this is the
        // default capsule size, centred in its weighted cell.
        shutterButton.setLayoutParams(new LinearLayout.LayoutParams(
                dp(120), dp(64)));
        final LinearLayout shutterCell = new LinearLayout(this);
        shutterCell.setGravity(Gravity.CENTER);
        shutterCell.addView(shutterButton);
        deck.addView(shutterCell, shutterLp);
        cartridgeView = new FilmCartridgeView(this);
        cartridgeView.setSkin(skin);
        cartridgeView.setOnFilmActionListener(
                new FilmCartridgeView.OnFilmActionListener() {
                    @Override
                    public void onStepFilm(int direction) {
                        stepFilm(direction);
                    }

                    @Override
                    public void onOpenDrawer() {
                        openFilmDrawer();
                    }
                });
        deck.addView(cartridgeView, new LinearLayout.LayoutParams(
                dp(96), dp(64)));
        mainCol.addView(deck, new LinearLayout.LayoutParams(-1, dp(108)));

        // --- settings panel: a card over the viewfinder, under the top bar.
        // Its height is capped at 70% of the screen so the ScrollView can
        // actually scroll when the content is long. ---
        settingsPanel = new android.widget.ScrollView(this);
        settingsPanel.setVisibility(View.GONE);
        settingsContent = new LinearLayout(this);
        settingsContent.setOrientation(LinearLayout.VERTICAL);
        settingsPanel.addView(settingsContent,
                new android.widget.ScrollView.LayoutParams(-1, -2));
        final int screenH = getResources().getDisplayMetrics().heightPixels;
        final FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(
                -1, (int) (screenH * 0.7f), Gravity.TOP);
        panelLp.topMargin = dp(52);
        root.addView(settingsPanel, panelLp);

        // --- film drawer: a bottom sheet over everything ---
        filmDrawer = new FilmDrawerView(this);
        filmDrawer.setSkin(skin);
        filmDrawer.setOnFilmPickListener(stock -> selectFilm(stock, true));
        root.addView(filmDrawer, new FrameLayout.LayoutParams(-1, -1));

        setContentView(root);
    }

    /** A hardware-styled text button: rounded panel colour, groove border,
     *  skin text. Used for the settings button and the settings-panel
     *  chips. */
    private android.widget.Button hardwareButton(String text) {
        final android.widget.Button b = new android.widget.Button(this);
        b.setText(text);
        b.setTextSize(13);
        b.setTextColor(skin.text);
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(skin.panel);
        bg.setCornerRadius(dp(skin.cardRadiusDp()));
        bg.setStroke(dp(1), skin.groove);
        b.setBackground(bg);
        b.setPadding(dp(8), 0, dp(8), 0);
        return b;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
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
    // ------------------------------------------------------------------ Phase 2: roll UI

    /** UI thread only. Keeps the cartridge window, the roll window, the
     *  shutter and the status line in sync with the roll. A roll is NEVER
     *  created here: loading a roll (and choosing its size) is the roll
     *  page's job, so the first camera entry in realistic mode does not
     *  silently pre-empt the size choice with a 36. With no roll in play
     *  the shutter is disabled and the status points at the roll page. */
    private void refreshRollUi() {
        if (cartridgeView == null || rollStatusView == null) return;
        // The cartridge shows the film the next shot (or the next roll)
        // starts on: the roll's film while shooting, the selected film
        // otherwise.
        final String film = realisticMode && currentRoll != null
                ? currentRoll.filmStock : selectedFilm;
        final FilmBoxArt.FilmInfo info = filmInfoFor(film);
        if (info != null) cartridgeView.setFilm(info);
        rollStatusView.setRealistic(realisticMode);
        if (!realisticMode) {
            if (!rendering) shutterButton.setEnabled(true);
            loadLastThumbnail();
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
            rollStatusView.setRoll("无卷", "去装卷");
            shutterButton.setEnabled(false);
            if (!rendering) setStatus("没有胶卷，去胶卷页装一卷。");
            return;
        }
        rollStatusView.setRoll(currentRoll.currentCount + "/" + currentRoll.size,
                filmDisplayName(currentRoll.filmStock));
        if (FilmRollStore.STATUS_SHOOTING.equals(currentRoll.status)) {
            if (!rendering) shutterButton.setEnabled(true);
            if (!rendering) {
                setStatus("已拍第 " + currentRoll.currentCount + "/" + currentRoll.size + " 张");
            }
        } else if (FilmRollStore.STATUS_READY_TO_DEVELOP.equals(currentRoll.status)) {
            shutterButton.setEnabled(false);
            if (!rendering) setStatus("本卷已拍满，去胶卷页冲洗。");
        } else {
            shutterButton.setEnabled(false);
            if (!rendering) setStatus("本卷正在冲洗，去胶卷页查看进度。");
        }
    }

    /** The roll window's tap: normal mode opens the last finished photo
     *  in the viewer; realistic mode opens the roll page (load a roll or
     *  cut early lives there). */
    private void onRollStatusClicked() {
        if (!realisticMode) {
            final String uri = CameraSettings.getLastFinishedUri(this);
            if (uri == null) {
                Toast.makeText(getApplicationContext(), "还没有成片，先拍一张。",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            final Intent view = new Intent(Intent.ACTION_VIEW);
            view.setDataAndType(Uri.parse(uri), "image/jpeg");
            view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                startActivity(view);
            } catch (Throwable t) {
                Toast.makeText(getApplicationContext(),
                        "打不开这张照片：" + t.getMessage(), Toast.LENGTH_LONG).show();
            }
            return;
        }
        startActivity(new Intent(this, FilmRollActivity.class));
    }

    /** Load the last finished photo's thumbnail into the roll window, on a
     *  worker thread. Skips when the Uri has not changed since the last
     *  load; a stale load (a newer photo arrived first) never overwrites
     *  the newer thumbnail. */
    private void loadLastThumbnail() {
        final String uri = CameraSettings.getLastFinishedUri(this);
        if (uri == null || uri.equals(lastThumbUri)) return;
        lastThumbUri = uri;
        final Uri parsed;
        try {
            parsed = Uri.parse(uri);
        } catch (Throwable t) {
            return;
        }
        new Thread(() -> {
            Bitmap bitmap = null;
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    bitmap = getContentResolver().loadThumbnail(
                            parsed, new Size(256, 256), null);
                } else {
                    try (InputStream in = getContentResolver().openInputStream(parsed)) {
                        final BitmapFactory.Options opts = new BitmapFactory.Options();
                        opts.inSampleSize = 8;
                        bitmap = BitmapFactory.decodeStream(in, null, opts);
                    }
                }
            } catch (Throwable ignored) {
            }
            final Bitmap done = bitmap;
            final String doneUri = uri;
            runOnUiThread(() -> {
                if (rollStatusView == null || done == null) return;
                if (!doneUri.equals(CameraSettings.getLastFinishedUri(
                        CameraActivity.this))) return;
                rollStatusView.setThumbnail(done);
            });
        }, "phase3-thumb").start();
    }

    // ------------------------------------------------------------------
    // Phase 3: film selection -- swipe the cartridge, or pick from the
    // drawer. The engine switch (setEngine) is what changes engines;
    // stepping never jumps engines on its own.
    // ------------------------------------------------------------------

    /** The active engine's films as boxes, in display order. */
    private List<FilmBoxArt.FilmInfo> filmInfosForEngine() {
        if (FilmRollStore.getEngine(this) == FilmRollStore.ENGINE_FOTUFILM) {
            return FilmBoxArt.stocksToInfos(
                    fotuStocks == null ? new ArrayList<FotuFilm.Stock>()
                            : fotuStocks);
        }
        return FilmBoxArt.presetsToInfos(FilmPresets.all());
    }

    /** The box for a stock id: the active engine's list first, then a
     *  direct build (a roll's film can belong to the other engine when
     *  the engine was switched after the roll was loaded). */
    private FilmBoxArt.FilmInfo filmInfoFor(String stock) {
        if (stock == null) return null;
        FilmBoxArt.FilmInfo info = FilmBoxArt.find(filmInfos, stock);
        if (info != null) return info;
        if (FotuFilm.isFotu(stock)) {
            final String id = FotuFilm.idOf(stock);
            if (fotuStocks != null) {
                for (FotuFilm.Stock s : fotuStocks) {
                    if (s.id.equals(id)) return FilmBoxArt.fromStock(s);
                }
            }
            return new FilmBoxArt.FilmInfo(stock, "", id, id,
                    FilmBoxArt.SCHEME_GENERIC);
        }
        return FilmBoxArt.fromPreset(FilmPresets.byFilm(stock));
    }

    /** Apply a film choice: the next shot (or the next roll) starts on it,
     *  the shooting roll's film follows until developing, and the choice
     *  is persisted per engine. Called by the cartridge swipe, the drawer,
     *  and the engine switch. */
    private void selectFilm(String stock, boolean announce) {
        if (stock == null) return;
        try {
            if (FotuFilm.isFotu(stock)) {
                selectedFilm = stock;
                // The Fotufilm render path ignores printStock (it uses the
                // stock's default medium); the paper stays the default.
                selectedPaper = FilmRenderService.DEFAULT_PAPER;
                FilmRollStore.setFotuFilmPreset(this, stock);
            } else {
                final FilmPresets.Preset preset = FilmPresets.byFilm(stock);
                selectedFilm = preset.filmStock;
                selectedPaper = preset.printStock;
                FilmRollStore.setFilmPreset(this, stock);
            }
            // A shooting (or ready) roll takes the new film: the film is a
            // render-time parameter, so it can change until developing.
            if (currentRoll != null
                    && (FilmRollStore.STATUS_SHOOTING.equals(currentRoll.status)
                    || FilmRollStore.STATUS_READY_TO_DEVELOP.equals(
                            currentRoll.status))) {
                FilmRollStore.setRollFilm(this, currentRoll.rollId,
                        selectedFilm, selectedPaper);
                currentRoll = FilmRollStore.getActiveRoll(this);
            }
            final FilmBoxArt.FilmInfo info = filmInfoFor(selectedFilm);
            if (info != null && cartridgeView != null) cartridgeView.setFilm(info);
            if (announce) {
                Toast.makeText(getApplicationContext(),
                        "胶片：" + filmDisplayName(selectedFilm),
                        Toast.LENGTH_SHORT).show();
            }
            refreshRollUi();
        } catch (Throwable t) {
            Toast.makeText(getApplicationContext(), "换片失败：" + t.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    /** Step one film in the active engine's list (+1 next, -1 previous),
     *  with wraparound. Called by the cartridge swipe; the cartridge's
     *  slide-in animation runs after the swap. */
    private void stepFilm(int direction) {
        final List<FilmBoxArt.FilmInfo> list = filmInfos;
        if (list == null || list.isEmpty()) {
            if (cartridgeView != null) cartridgeView.springBack();
            return;
        }
        if (list.size() == 1) {
            if (cartridgeView != null) cartridgeView.springBack();
            return;
        }
        int at = -1;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).stockId.equals(selectedFilm)) {
                at = i;
                break;
            }
        }
        if (at < 0) at = 0;
        final int next = (at + direction + list.size()) % list.size();
        selectFilm(list.get(next).stockId, true);
        if (cartridgeView != null) cartridgeView.animateIn(direction);
    }

    /** The Fotufilm fallback: the catalog's first stock, or null when the
     *  catalog is empty (no Fotufilm stocks shipped). */
    private String fotuFallback() {
        if (fotuStocks == null || fotuStocks.isEmpty()) return null;
        return FotuFilm.PREFIX + fotuStocks.get(0).id;
    }

    /** Open the drawer for the active engine's films. */
    private void openFilmDrawer() {
        if (filmDrawer == null) return;
        filmInfos = filmInfosForEngine();
        filmDrawer.show(filmInfos, selectedFilm,
                FilmRollStore.getEngine(this) == FilmRollStore.ENGINE_FOTUFILM
                        ? "Fotufilm" : "SpektraLab");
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
    // ------------------------------------------------------------------
    // Phase 3: shooting controls. The dial, the switches and the chips
    // call the setters below; syncAllControls brings every control's
    // position and visibility in line with the stored settings and the
    // device caps (readCaps). In manual exposure the AE-only controls
    // (exposure compensation, flash, metering) stay visible but are
    // dimmed and refuse with a toast: hiding them would look like the
    // page broke.
    // ------------------------------------------------------------------

    /** Bring every control in line with the stored settings and the
     *  device caps. Called on entry, after the camera opens, and after
     *  any control changes. */
    private void syncAllControls() {
        if (flashSwitch == null) return;
        final boolean manual = CameraSettings.isManual(this);
        flashSwitch.setPosition(CameraSettings.getFlash(this), false);
        flashSwitch.setVisibility(hasFlash ? View.VISIBLE : View.GONE);
        flashSwitch.setEnabled(!manual);
        engineSwitch.setPosition(
                FilmRollStore.getEngine(this) == FilmRollStore.ENGINE_FOTUFILM
                        ? 1 : 0, false);
        engineSwitch.setVisibility(
                fotuStocks == null || fotuStocks.isEmpty()
                        ? View.GONE : View.VISIBLE);
        evDial.setEv(CameraSettings.getEv(this));
        evDial.setManual(manual);
        lensStrip.setPosition(lensPosition(CameraSettings.getLens(this)), false);
        if (overlayView != null) {
            overlayView.setGridMode(CameraSettings.getGrid(this));
            overlayView.setLevelEnabled(CameraSettings.getLevel(this));
        }
        if (shutterButton != null) {
            shutterButton.setFastCapture(CameraSettings.getFastCapture(this));
        }
        if (cartridgeView != null) {
            cartridgeView.setFast(CameraSettings.getFastCapture(this));
        }
        filmInfos = filmInfosForEngine();
        updateLevelSensor();
        syncSettingsPanel();
    }

    private int lensPosition(String lens) {
        if (CameraSettings.LENS_WIDE.equals(lens)) return 0;
        if (CameraSettings.LENS_TELE.equals(lens)) return 2;
        return 1;
    }

    /** Apply a new skin everywhere: body, deck, every hardware view, the
     *  settings panel, and the shutter's shape (capsule vs circle). */
    private void applySkin(CameraSkin next) {
        if (next == null) return;
        skin = next;
        skin.save(this);
        if (rootView != null) rootView.setBackgroundColor(skin.body);
        if (deckView != null) deckView.setBackgroundColor(skin.panel);
        if (statusText != null) statusText.setTextColor(skin.textDim);
        if (shutterButton != null) {
            shutterButton.setSkin(skin);
            shutterButton.setLayoutParams(new LinearLayout.LayoutParams(
                    skin.shutterIsCircle() ? dp(76) : dp(120), dp(64)));
        }
        if (rollStatusView != null) rollStatusView.setSkin(skin);
        if (cartridgeView != null) cartridgeView.setSkin(skin);
        if (filmDrawer != null) filmDrawer.setSkin(skin);
        if (evDial != null) evDial.setSkin(skin);
        if (flashSwitch != null) flashSwitch.setSkin(skin);
        if (engineSwitch != null) engineSwitch.setSkin(skin);
        if (lensStrip != null) lensStrip.setSkin(skin);
        if (overlayView != null) overlayView.setSkin(skin);
        if (settingsButton != null) tintHardwareButton(settingsButton);
        if (settingsBuilt) {
            buildSettingsPanelContent();
            syncSettingsPanel();
        }
        syncAllControls();
        refreshRollUi();
    }

    /** Re-tint a hardware button to the current skin. */
    private void tintHardwareButton(android.widget.Button b) {
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(skin.panel);
        bg.setCornerRadius(dp(skin.cardRadiusDp()));
        bg.setStroke(dp(1), skin.groove);
        b.setBackground(bg);
        b.setTextColor(skin.text);
    }

    /** Style one chip: selected is the accent block, the rest are panel. */
    private void styleChip(android.widget.Button chip, boolean selected) {
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(selected ? skin.accent : skin.panel);
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), selected ? skin.accentDark : skin.groove);
        chip.setBackground(bg);
        chip.setTextColor(selected ? skin.accentText : skin.text);
    }

    // ------------------------------------------------------------------
    // Settings panel
    // ------------------------------------------------------------------

    private void toggleSettingsPanel() {
        if (settingsPanel == null) return;
        if (settingsPanel.getVisibility() == View.VISIBLE) {
            settingsPanel.setVisibility(View.GONE);
            return;
        }
        if (filmDrawer != null && filmDrawer.isShowing()) filmDrawer.hide();
        if (!settingsBuilt) buildSettingsPanelContent();
        syncSettingsPanel();
        settingsPanel.setVisibility(View.VISIBLE);
    }

    /** Build the panel's content once (after the caps are read). Called
     *  again on a skin change, so every colour follows the new skin. */
    private void buildSettingsPanelContent() {
        if (settingsContent == null) return;
        settingsContent.removeAllViews();
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(skin.panel);
        final float r = dp(skin.cardRadiusDp());
        bg.setCornerRadii(new float[]{0, 0, 0, 0, r, r, r, r});
        bg.setStroke(dp(1), skin.groove);
        settingsContent.setBackground(bg);
        settingsContent.setPadding(dp(16), dp(12), dp(16), dp(16));

        settingsContent.addView(sectionLabel("取景"));
        gridSwitch = new SlideSwitchView(this,
                new String[]{"关", "九宫格", "黄金分割"}, false);
        gridSwitch.setSkin(skin);
        gridSwitch.setOnPositionChangeListener(pos -> {
            CameraSettings.setGrid(CameraActivity.this, pos);
            if (overlayView != null) overlayView.setGridMode(pos);
        });
        settingsContent.addView(gridSwitch,
                new LinearLayout.LayoutParams(-1, dp(36)));
        settingsContent.addView(sectionLabel("水平仪"));
        levelSwitch = new SlideSwitchView(this,
                new String[]{"关", "开"}, false);
        levelSwitch.setSkin(skin);
        levelSwitch.setOnPositionChangeListener(pos -> {
            CameraSettings.setLevel(CameraActivity.this, pos == 1);
            if (overlayView != null) overlayView.setLevelEnabled(pos == 1);
            updateLevelSensor();
        });
        settingsContent.addView(levelSwitch,
                new LinearLayout.LayoutParams(-1, dp(36)));

        settingsContent.addView(sectionLabel("皮肤"));
        themeButtonRow = new LinearLayout(this);
        themeButtonRow.setOrientation(LinearLayout.HORIZONTAL);
        for (CameraSkin.Theme theme : CameraSkin.Theme.values()) {
            final android.widget.Button b =
                    hardwareButton(CameraSkin.themeLabel(theme));
            b.setTag(theme);
            b.setOnClickListener(v -> applySkin(CameraSkin.of(
                    (CameraSkin.Theme) v.getTag(), skin.chassis)));
            final LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(0, dp(36), 1f);
            lp.setMargins(dp(3), 0, dp(3), 0);
            themeButtonRow.addView(b, lp);
        }
        settingsContent.addView(themeButtonRow,
                new LinearLayout.LayoutParams(-1, -2));
        settingsContent.addView(sectionLabel("机身"));
        chassisButtonRow = new LinearLayout(this);
        chassisButtonRow.setOrientation(LinearLayout.HORIZONTAL);
        for (CameraSkin.Chassis chassis : CameraSkin.Chassis.values()) {
            final android.widget.Button b =
                    hardwareButton(CameraSkin.chassisLabel(chassis));
            b.setTag(chassis);
            b.setOnClickListener(v -> applySkin(CameraSkin.of(
                    skin.theme, (CameraSkin.Chassis) v.getTag())));
            final LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(0, dp(36), 1f);
            lp.setMargins(dp(3), 0, dp(3), 0);
            chassisButtonRow.addView(b, lp);
        }
        settingsContent.addView(chassisButtonRow,
                new LinearLayout.LayoutParams(-1, -2));

        settingsContent.addView(sectionLabel("拟真胶卷"));
        realisticSwitch = new SlideSwitchView(this,
                new String[]{"关", "开"}, false);
        realisticSwitch.setSkin(skin);
        realisticSwitch.setOnPositionChangeListener(pos -> setRealistic(pos == 1));
        settingsContent.addView(realisticSwitch,
                new LinearLayout.LayoutParams(-1, dp(36)));
        final TextView realisticNote = new TextView(this);
        realisticNote.setText("开：快门只存原片，不弹预览，不进相册；满卷或剪片后去冲洗室冲洗。"
                + "关：拍完即渲染出片。");
        realisticNote.setTextSize(11);
        realisticNote.setTextColor(skin.textDim);
        realisticNote.setPadding(0, dp(4), 0, 0);
        settingsContent.addView(realisticNote,
                new LinearLayout.LayoutParams(-1, -2));
        settingsContent.addView(sectionLabel("极速抓拍"));
        fastCaptureSwitch = new SlideSwitchView(this,
                new String[]{"关", "开"}, false);
        fastCaptureSwitch.setSkin(skin);
        fastCaptureSwitch.setOnPositionChangeListener(pos ->
                setFastCapture(pos == 1));
        settingsContent.addView(fastCaptureSwitch,
                new LinearLayout.LayoutParams(-1, dp(36)));
        final TextView fastNote = new TextView(this);
        fastNote.setText("开：跳过快门下陷与切卷滑动画，抓拍更快。");
        fastNote.setTextSize(11);
        fastNote.setTextColor(skin.textDim);
        fastNote.setPadding(0, dp(4), 0, 0);
        settingsContent.addView(fastNote,
                new LinearLayout.LayoutParams(-1, -2));

        settingsContent.addView(sectionLabel("专业控制"));
        wbChipRow = chipSection("白平衡");
        settingsContent.addView(sectionLabel("测光"));
        meteringSwitch = new SlideSwitchView(this,
                new String[]{"矩阵", "中央重点", "点"}, false);
        meteringSwitch.setSkin(skin);
        meteringSwitch.setOnPositionChangeListener(pos -> setMetering(pos));
        settingsContent.addView(meteringSwitch,
                new LinearLayout.LayoutParams(-1, dp(36)));
        shutterChipRow = chipSection("快门");
        isoChipRow = chipSection("ISO");

        final android.widget.Button closePanel = hardwareButton("关闭面板");
        closePanel.setOnClickListener(v -> {
            if (settingsPanel != null) settingsPanel.setVisibility(View.GONE);
        });
        final LinearLayout.LayoutParams closeLp =
                new LinearLayout.LayoutParams(-1, dp(40));
        closeLp.topMargin = dp(16);
        settingsContent.addView(closePanel, closeLp);
        final android.widget.Button closeCamera = hardwareButton("关闭相机");
        closeCamera.setOnClickListener(v -> finish());
        final LinearLayout.LayoutParams quitLp =
                new LinearLayout.LayoutParams(-1, dp(40));
        quitLp.topMargin = dp(8);
        settingsContent.addView(closeCamera, quitLp);

        settingsBuilt = true;
        rebuildSettingsChips();
    }

    private TextView sectionLabel(String text) {
        final TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(12);
        label.setTextColor(skin.textDim);
        label.setPadding(0, dp(12), 0, dp(6));
        return label;
    }

    /** A chip section: label + a horizontally scrolling row of chips.
     *  Returns the row the chips go into. */
    private LinearLayout chipSection(String label) {
        settingsContent.addView(sectionLabel(label));
        final HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        scroll.addView(row, new LinearLayout.LayoutParams(-2, -2));
        settingsContent.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    /** Sync the panel's switches and chips to the stored settings. A
     *  no-op until the panel is built. */
    private void syncSettingsPanel() {
        if (!settingsBuilt) return;
        if (gridSwitch != null) {
            gridSwitch.setPosition(CameraSettings.getGrid(this), false);
        }
        if (levelSwitch != null) {
            levelSwitch.setPosition(CameraSettings.getLevel(this) ? 1 : 0, false);
        }
        if (realisticSwitch != null) {
            realisticSwitch.setPosition(realisticMode ? 1 : 0, false);
        }
        if (fastCaptureSwitch != null) {
            fastCaptureSwitch.setPosition(
                    CameraSettings.getFastCapture(this) ? 1 : 0, false);
        }
        if (meteringSwitch != null) {
            meteringSwitch.setPosition(CameraSettings.getMetering(this), false);
            meteringSwitch.setEnabled(!CameraSettings.isManual(this));
        }
        syncSkinButtons();
        final String signature = chipCapsSignature();
        if (!signature.equals(chipCapsSignature)) {
            chipCapsSignature = signature;
            rebuildSettingsChips();
        }
        if (wbChipRow != null) {
            syncChipRow(wbChipRow, CameraSettings.getWb(this));
        }
        if (shutterChipRow != null) {
            syncChipRow(shutterChipRow, CameraSettings.getShutterNs(this));
        }
        if (isoChipRow != null) {
            syncChipRow(isoChipRow, CameraSettings.getIso(this));
        }
    }

    private void syncSkinButtons() {
        if (themeButtonRow != null) {
            for (int i = 0; i < themeButtonRow.getChildCount(); i++) {
                final View child = themeButtonRow.getChildAt(i);
                if (!(child instanceof android.widget.Button)) continue;
                final boolean selected =
                        skin.theme.equals(child.getTag());
                styleChip((android.widget.Button) child, selected);
            }
        }
        if (chassisButtonRow != null) {
            for (int i = 0; i < chassisButtonRow.getChildCount(); i++) {
                final View child = chassisButtonRow.getChildAt(i);
                if (!(child instanceof android.widget.Button)) continue;
                final boolean selected =
                        skin.chassis.equals(child.getTag());
                styleChip((android.widget.Button) child, selected);
            }
        }
    }

    /** The caps the chip rows depend on, as one string. When it changes
     *  (a lens switch re-read the caps), the rows are rebuilt. */
    private String chipCapsSignature() {
        final StringBuilder sb = new StringBuilder();
        sb.append(awbModes == null ? -1 : awbModes.length).append('|');
        sb.append(exposureRange == null ? "null" : exposureRange.toString())
                .append('|');
        sb.append(isoRange == null ? "null" : isoRange.toString()).append('|');
        sb.append(canMeterRegions).append('|').append(manualSensor);
        return sb.toString();
    }

    /** Rebuild the WB / shutter / ISO chip rows from the current caps. */
    private void rebuildSettingsChips() {
        if (wbChipRow != null) {
            wbChipRow.removeAllViews();
            if (awbModes != null && awbModes.length > 0) {
                for (int mode : CameraSettings.WB_OPTIONS) {
                    if (!containsInt(awbModes, mode)) continue;
                    addChip(wbChipRow, CameraSettings.wbLabel(mode), mode,
                            v -> setWb((Integer) v));
                }
            }
        }
        if (shutterChipRow != null) {
            shutterChipRow.removeAllViews();
            if (manualSensor && exposureRange != null) {
                addChip(shutterChipRow, "自动", CameraSettings.SHUTTER_AUTO,
                        v -> setShutterNs((Long) v));
                for (long ns : CameraSettings.SHUTTER_OPTIONS_NS) {
                    if (!inRange(exposureRange, ns)) continue;
                    addChip(shutterChipRow, CameraSettings.shutterLabel(ns), ns,
                            v -> setShutterNs((Long) v));
                }
            }
        }
        if (isoChipRow != null) {
            isoChipRow.removeAllViews();
            if (manualSensor && isoRange != null) {
                addChip(isoChipRow, "自动", CameraSettings.ISO_AUTO,
                        v -> setIso((Integer) v));
                for (int iso : CameraSettings.ISO_OPTIONS) {
                    if (!inRangeInt(isoRange, iso)) continue;
                    addChip(isoChipRow, String.valueOf(iso), iso,
                            v -> setIso((Integer) v));
                }
            }
        }
        chipCapsSignature = chipCapsSignature();
    }

    private interface ChipCallback {
        void onChip(Object value);
    }

    private void addChip(LinearLayout row, String label, Object value,
                         ChipCallback cb) {
        final android.widget.Button chip = hardwareButton(label);
        chip.setTextSize(12);
        chip.setTag(value);
        chip.setOnClickListener(v -> cb.onChip(value));
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-2, dp(34));
        lp.setMargins(dp(3), 0, dp(3), 0);
        row.addView(chip, lp);
    }

    private void syncChipRow(LinearLayout row, Object current) {
        for (int i = 0; i < row.getChildCount(); i++) {
            final View child = row.getChildAt(i);
            if (!(child instanceof android.widget.Button)) continue;
            final boolean selected = current != null
                    && current.equals(child.getTag());
            styleChip((android.widget.Button) child, selected);
        }
    }

    // ------------------------------------------------------------------
    // The setters: one per control. The dial, the switches and the chips
    // call these; each saves, re-applies to the live preview, and syncs
    // the panel. A setter that refuses (manual mode, missing cap) puts
    // the control back with syncAllControls and says why.
    // ------------------------------------------------------------------

    private void setEv(float ev) {
        if (evRange == null || evStep == null) return;
        if (CameraSettings.isManual(this)) return;
        final float step = evStep.floatValue();
        final float lo = evRange.getLower() * step;
        final float hi = evRange.getUpper() * step;
        float v = ev;
        if (v < lo) v = lo;
        if (v > hi) v = hi;
        CameraSettings.setEv(this, v);
        refreshPreview();
    }

    private void setFlash(int flash) {
        if (!hasFlash) return;
        if (CameraSettings.isManual(this)) {
            Toast.makeText(getApplicationContext(), "手动曝光下闪光灯不可用。",
                    Toast.LENGTH_SHORT).show();
            syncAllControls();
            return;
        }
        CameraSettings.setFlash(this, flash);
        refreshPreview();
    }

    private void setWb(int mode) {
        if (awbModes == null || awbModes.length == 0) return;
        if (!containsInt(awbModes, mode)) return;
        CameraSettings.setWb(this, mode);
        refreshPreview();
        syncSettingsPanel();
    }

    private void setMetering(int metering) {
        if (!canMeterRegions) return;
        if (CameraSettings.isManual(this)) {
            Toast.makeText(getApplicationContext(), "手动曝光下测光模式不可用。",
                    Toast.LENGTH_SHORT).show();
            syncAllControls();
            return;
        }
        CameraSettings.setMetering(this, metering);
        refreshPreview();
    }

    private void setShutterNs(long ns) {
        if (!manualSensor || exposureRange == null) return;
        if (ns != CameraSettings.SHUTTER_AUTO && !inRange(exposureRange, ns)) return;
        CameraSettings.setShutterNs(this, ns);
        refreshPreview();
        syncAllControls();
        syncSettingsPanel();
    }

    private void setIso(int iso) {
        if (!manualSensor || isoRange == null) return;
        if (iso != CameraSettings.ISO_AUTO && !inRangeInt(isoRange, iso)) return;
        CameraSettings.setIso(this, iso);
        refreshPreview();
        syncAllControls();
        syncSettingsPanel();
    }

    /** Switch to a lens bucket. Same physical camera (a single-lens phone,
     *  or wide == main): only the zoom crop can change (tele on the main
     *  camera). Otherwise the camera reopens on the new id. */
    private void setLens(String lens) {
        final String nextId = cameraIdForLens(lens);
        final String curId = chosenCameraId();
        CameraSettings.setLens(this, lens);
        if (nextId != null && nextId.equals(curId)) {
            zoomFactor = chosenZoom();
            syncAllControls();
            if (zoomFactor > 1.01f) refreshPreview();
            return;
        }
        if (nextId == null) {
            Toast.makeText(getApplicationContext(), "这台设备没有摄像头。",
                    Toast.LENGTH_LONG).show();
            syncAllControls();
            return;
        }
        closeCamera();
        resolveLensesAndCaps();
        zoomFactor = chosenZoom();
        syncAllControls();
        startCamera();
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

    private int firstAvailableIso() {
        for (int option : CameraSettings.ISO_OPTIONS) {
            if (inRangeInt(isoRange, option)) return option;
        }
        return CameraSettings.ISO_AUTO;
    }

    /** Switch the render engine. The film follows: each engine keeps its
     *  own last film, so switching back restores the other engine's film
     *  instead of resetting it to the default. */
    private void setEngine(int engine) {
        if (engine == FilmRollStore.ENGINE_FOTUFILM
                && (fotuStocks == null || fotuStocks.isEmpty())) {
            Toast.makeText(getApplicationContext(), "这台设备没有 Fotufilm 胶片。",
                    Toast.LENGTH_SHORT).show();
            syncAllControls();
            return;
        }
        FilmRollStore.setEngine(this, engine);
        filmInfos = filmInfosForEngine();
        selectedFilm = FilmRollStore.getActiveFilmPreset(this, fotuFallback());
        selectedPaper = FilmPresets.byFilm(selectedFilm).printStock;
        Toast.makeText(getApplicationContext(), "引擎："
                + (engine == FilmRollStore.ENGINE_FOTUFILM ? "Fotufilm" : "SpektraLab"),
                Toast.LENGTH_SHORT).show();
        syncAllControls();
        refreshRollUi();
    }

    /** The realistic-mode switch (settings panel). The home pill is gone;
     *  this is the only switch now. */
    private void setRealistic(boolean on) {
        FilmRollStore.setRealisticMode(this, on);
        realisticMode = on;
        Toast.makeText(getApplicationContext(), on
                ? "拟真模式已开：拍完不直接出片，按胶卷走。"
                : "拟真模式已关：拍完即出片。", Toast.LENGTH_SHORT).show();
        syncAllControls();
        refreshRollUi();
    }

    /** Fast capture: skip the shutter sink and the cartridge slide, so the
     *  capture path starts at once. */
    private void setFastCapture(boolean on) {
        CameraSettings.setFastCapture(this, on);
        if (shutterButton != null) shutterButton.setFastCapture(on);
        if (cartridgeView != null) cartridgeView.setFast(on);
        syncSettingsPanel();
    }

    /** Register the level sensor while the page is resumed and the level
     *  is enabled; otherwise unregister it. */
    private void updateLevelSensor() {
        if (sensorManager == null || accelerometer == null) return;
        final boolean want = resumed && CameraSettings.getLevel(this);
        try {
            if (want) {
                sensorManager.registerListener(levelListener, accelerometer,
                        SensorManager.SENSOR_DELAY_UI);
            } else {
                sensorManager.unregisterListener(levelListener);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onBackPressed() {
        if (filmDrawer != null && filmDrawer.isShowing()) {
            filmDrawer.hide();
            return;
        }
        if (settingsPanel != null
                && settingsPanel.getVisibility() == View.VISIBLE) {
            settingsPanel.setVisibility(View.GONE);
            return;
        }
        super.onBackPressed();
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
     *  null / false, and syncAllControls hides the control that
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
        syncAllControls();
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
                // Phase 3: remember the finished photo, so the bottom
                // deck's thumbnail window can show it.
                CameraSettings.setLastFinishedUri(
                        CameraActivity.this, finished.toString());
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
