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
import android.view.ViewGroup.LayoutParams;
import android.view.animation.DecelerateInterpolator;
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

    /** Phase 3 (polish): the tactile hardware deck, translated from the
     *  HTML/CSS prototype. Top bar: flash pill | engine pill toggle |
     *  settings pill. Viewfinder: housing + rounded screen + state pills
     *  + shutter flash + lens strip. EV: label + readout chip + dial
     *  well. Bottom deck: roll window | shutter | cartridge, 62dp tall,
     *  no panel background (the body is the deck). */
    private ShutterButtonView shutterButton;
    private RollStatusView rollStatusView;
    private FilmCartridgeView cartridgeView;
    private FilmDrawerView filmDrawer;
    private EvDialView evDial;
    private TextView evReadout;
    private TactilePillButton flashButton;
    private EngineSwitchView engineSwitch;
    private SlideSwitchView lensStrip;
    private CameraOverlayView overlayView;
    /** The viewfinder housing (well, 22dp radius) -- a field, not a
     *  local, so applySkin can re-tint it when the skin changes. */
    private FrameLayout finderHousing;
    /** The flexible container the housing is centred in (weight 1): it
     *  takes the leftover height between the top bar and the EV section,
     *  so the housing -- sized to the preview aspect, not stretched --
     *  sits centred instead of filling the whole middle with grey. */
    private FrameLayout housingContainer;
    private TactilePillButton settingsButton;
    private TextView vfEnginePill;
    private TextView vfFilmPill;
    private TextView vfBlindPill;
    private View flashView;
    private FrameLayout settingsSheet;
    private View settingsDim;
    private android.widget.ScrollView settingsScroll;
    private LinearLayout settingsContent;
    private View rootView;
    private LinearLayout deckView;
    private boolean resumed = false;
    /** Settings-sheet controls, kept so syncSettingsPanel can update them
     *  without rebuilding the sheet. */
    private HwSwitchView gridSwitch;
    private HwSwitchView levelSwitch;
    private HwSwitchView realisticSwitch;
    private HwSwitchView fastCaptureSwitch;
    private LinearLayout meteringRow;
    private LinearLayout wbChipRow;
    private LinearLayout shutterChipRow;
    private LinearLayout isoChipRow;
    private LinearLayout themeButtonRow;
    private LinearLayout chassisButtonRow;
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
        mainCol.setPadding((int) dp(16), 0, (int) dp(16), (int) dp(18));
        root.addView(mainCol, new FrameLayout.LayoutParams(-1, -1));

        // targetSdk 36 enforces edge-to-edge (Android 15+): the window
        // draws behind the status and navigation bars, so the page must
        // pad itself by the system insets. Without this the top bar sits
        // UNDER the status bar -- its buttons overlap the clock/signal/
        // battery icons and cannot be tapped at all (build #36 bug).
        // The listener fires on attach and on every inset change; in the
        // (non-edge-to-edge) case the system reports 0 and nothing moves.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            final int top = insets.getSystemWindowInsetTop();
            final int bottom = insets.getSystemWindowInsetBottom();
            mainCol.setPadding((int) dp(16), top, (int) dp(16),
                    (int) dp(18) + bottom);
            return insets;
        });

        // --- top bar: flash pill | engine toggle | settings pill ---
        // (The system status bar is drawn by the OS above this bar; the
        // activity is not fullscreen, so nothing overlaps it. The bar
        // itself is tinted to the body colour by applySystemBars, so it
        // reads as the prototype's safe-status-bar row.)
        final LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(0, (int) dp(8), 0, (int) dp(8));
        flashButton = new TactilePillButton(this);
        flashButton.setSkin(skin);
        flashButton.setTextSize(12);
        flashButton.setTypeface(null, android.graphics.Typeface.BOLD);
        flashButton.setTextColor(skin.text);
        flashButton.setGravity(Gravity.CENTER);
        flashButton.setPadding((int) dp(12), 0, (int) dp(12), 0);
        flashButton.setOnClickListener(v -> cycleFlash());
        topBar.addView(flashButton, new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, (int) dp(36)));
        engineSwitch = new EngineSwitchView(this);
        engineSwitch.setSkin(skin);
        engineSwitch.setOnPositionChangeListener(pos -> setEngine(
                pos == 1 ? FilmRollStore.ENGINE_FOTUFILM
                        : FilmRollStore.ENGINE_SPEKTRALAB));
        final LinearLayout.LayoutParams engineLp =
                new LinearLayout.LayoutParams(0, (int) dp(36), 1f);
        engineLp.setMargins((int) dp(10), 0, (int) dp(10), 0);
        topBar.addView(engineSwitch, engineLp);
        settingsButton = new TactilePillButton(this);
        settingsButton.setSkin(skin);
        settingsButton.setText("设置");
        settingsButton.setTextSize(12);
        settingsButton.setTypeface(null, android.graphics.Typeface.BOLD);
        settingsButton.setTextColor(skin.text);
        settingsButton.setGravity(Gravity.CENTER);
        settingsButton.setOnClickListener(v -> toggleSettingsPanel());
        topBar.addView(settingsButton, new LinearLayout.LayoutParams(
                (int) dp(64), (int) dp(36)));
        mainCol.addView(topBar, new LinearLayout.LayoutParams(-1,
                (int) dp(52)));

        // --- viewfinder: housing (well, 22dp) + rounded screen (17dp) ---
        // The housing is sized to the PREVIEW's aspect (layoutHousing),
        // not stretched to fill the middle: a weight-1 housing on a tall
        // phone is ~2x too tall and the preview letterboxes inside it
        // with huge grey bands top and bottom (build #36 bug). The
        // housing lives centred in a weight-1 container, so the leftover
        // height is body-coloured space around the frame, not grey
        // inside it.
        housingContainer = new FrameLayout(this);
        mainCol.addView(housingContainer, new LinearLayout.LayoutParams(
                -1, 0, 1f));
        finderHousing = new FrameLayout(this);
        final GradientDrawable housingBg = new GradientDrawable();
        housingBg.setColor(skin.well);
        housingBg.setCornerRadius(dp(22));
        housingBg.setStroke((int) Math.max(1f, dp(1)), skin.border);
        finderHousing.setBackground(housingBg);
        finderHousing.setPadding((int) dp(5), (int) dp(5), (int) dp(5),
                (int) dp(5));
        // Initial height from the display width, default 4:3 preview;
        // layoutHousing() refines it from the measured width and the
        // real preview aspect once the camera opens.
        final float housingW0 = getResources().getDisplayMetrics()
                .widthPixels - dp(32);
        final int initHousingH = (int) ((housingW0 - dp(10)) * 3f / 4f
                + dp(10));
        housingContainer.addView(finderHousing,
                new FrameLayout.LayoutParams(-1, initHousingH,
                        Gravity.CENTER));
        final FrameLayout screen = new FrameLayout(this);
        screen.setClipToOutline(true);
        screen.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline o) {
                o.setRoundRect(0, 0, view.getWidth(), view.getHeight(),
                        dp(17));
            }
        });
        finderHousing.addView(screen, new FrameLayout.LayoutParams(-1, -1));
        previewView = new AutoFitTextureView(this);
        previewView.setLayoutParams(new FrameLayout.LayoutParams(-1, -1,
                Gravity.CENTER));
        screen.addView(previewView);
        overlayView = new CameraOverlayView(this);
        overlayView.setSkin(skin);
        overlayView.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        screen.addView(overlayView);
        // State pills, top-left: engine + film. Top-right: blind mode.
        final LinearLayout pillRow = new LinearLayout(this);
        pillRow.setOrientation(LinearLayout.HORIZONTAL);
        final FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.LEFT);
        pillLp.setMargins((int) dp(10), (int) dp(10), 0, 0);
        screen.addView(pillRow, pillLp);
        vfEnginePill = pillText("SPEKTRALAB", 0x8C000000, 0xFFFFFFFF);
        pillRow.addView(vfEnginePill);
        vfFilmPill = pillText("", 0x73000000, 0xFFFDE68A);
        final LinearLayout.LayoutParams filmPillLp =
                new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                        LayoutParams.WRAP_CONTENT);
        filmPillLp.leftMargin = (int) dp(6);
        pillRow.addView(vfFilmPill, filmPillLp);
        vfBlindPill = pillText("盲拍", 0xFFFBBF24, 0xFF000000);
        vfBlindPill.setVisibility(View.GONE);
        final FrameLayout.LayoutParams blindLp = new FrameLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.RIGHT);
        blindLp.setMargins(0, (int) dp(10), (int) dp(10), 0);
        screen.addView(vfBlindPill, blindLp);
        // Shutter flash overlay (white, fades on capture).
        flashView = new View(this);
        flashView.setBackgroundColor(0xFFFFFDF7);
        flashView.setAlpha(0f);
        flashView.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        screen.addView(flashView);
        // The lens strip (reference image 1's zoom rail): a vertical
        // slide switch on the viewfinder's right edge.
        lensStrip = new SlideSwitchView(this,
                new String[]{"广", "主", "长"}, true);
        lensStrip.setSkin(skin);
        lensStrip.setOnPositionChangeListener(pos -> setLens(
                pos == 0 ? CameraSettings.LENS_WIDE
                        : pos == 2 ? CameraSettings.LENS_TELE
                        : CameraSettings.LENS_MAIN));
        final FrameLayout.LayoutParams lensLp = new FrameLayout.LayoutParams(
                (int) dp(52), (int) dp(180),
                Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        lensLp.rightMargin = (int) dp(8);
        finderHousing.addView(lensStrip, lensLp);
        // Default preview aspect until the camera opens and reports the
        // real one (createSession calls layoutHousing then).
        previewView.setAspectRatio(4, 3);
        finderHousing.post(() -> layoutHousing());

        // --- status strip (thin, under the viewfinder) ---
        statusText = new TextView(this);
        statusText.setText("取景中");
        statusText.setTextColor(skin.textDim);
        statusText.setTextSize(12);
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(0, (int) dp(2), 0, (int) dp(2));
        mainCol.addView(statusText, new LinearLayout.LayoutParams(-1, -2));

        // --- EV section: label + readout chip, then the dial well ---
        final LinearLayout evSection = new LinearLayout(this);
        evSection.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout evLabelRow = new LinearLayout(this);
        evLabelRow.setOrientation(LinearLayout.HORIZONTAL);
        evLabelRow.setGravity(Gravity.CENTER_VERTICAL);
        final TextView evLabel = new TextView(this);
        evLabel.setText("曝光补偿 EV");
        evLabel.setTextSize(11);
        evLabel.setTypeface(null, android.graphics.Typeface.BOLD);
        evLabel.setTextColor(skin.textDim);
        evLabel.setLayoutParams(new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
        evLabelRow.addView(evLabel);
        evReadout = new TextView(this);
        evReadout.setText("±0.0 EV");
        evReadout.setTextSize(12);
        evReadout.setTypeface(android.graphics.Typeface.MONOSPACE,
                android.graphics.Typeface.BOLD);
        evReadout.setTextColor(skin.accentSecondary);
        evReadout.setGravity(Gravity.CENTER);
        evReadout.setPadding((int) dp(8), (int) dp(2), (int) dp(8),
                (int) dp(2));
        final GradientDrawable readoutBg = new GradientDrawable();
        readoutBg.setColor(skin.well);
        readoutBg.setCornerRadius(dp(6));
        evReadout.setBackground(readoutBg);
        evLabelRow.addView(evReadout);
        evSection.addView(evLabelRow);
        evDial = new EvDialView(this);
        evDial.setSkin(skin);
        evDial.setOnEvChangeListener(ev -> setEv(ev));
        final LinearLayout.LayoutParams dialLp =
                new LinearLayout.LayoutParams(-1, (int) dp(38));
        dialLp.topMargin = (int) dp(4);
        evSection.addView(evDial, dialLp);
        final LinearLayout.LayoutParams evLp =
                new LinearLayout.LayoutParams(-1, LayoutParams.WRAP_CONTENT);
        evLp.topMargin = (int) dp(10);
        evLp.bottomMargin = (int) dp(10);
        mainCol.addView(evSection, evLp);

        // --- bottom deck: roll window | physical shutter | film cartridge ---
        // No panel background: the deck sits on the body, per the
        // prototype. Columns 74 / 1fr / 82 (capsule) or 76 / 76 / 84
        // (toy-dial), gap 10dp, height 62dp (68dp on toy-dial).
        final LinearLayout deck = new LinearLayout(this);
        deck.setOrientation(LinearLayout.HORIZONTAL);
        deck.setGravity(Gravity.CENTER_VERTICAL);
        deckView = deck;
        rollStatusView = new RollStatusView(this);
        rollStatusView.setSkin(skin);
        rollStatusView.setOnClickListener(v -> onRollStatusClicked());
        final LinearLayout.LayoutParams rollLp =
                new LinearLayout.LayoutParams((int) dp(skin.deckLeftDp()),
                        (int) dp(skin.deckHeightDp()));
        rollLp.rightMargin = (int) dp(10);
        deck.addView(rollStatusView, rollLp);
        shutterButton = new ShutterButtonView(this);
        shutterButton.setSkin(skin);
        shutterButton.setOnShutterListener(() -> takePicture());
        final LinearLayout shutterCell = new LinearLayout(this);
        shutterCell.setGravity(Gravity.CENTER);
        shutterCell.addView(shutterButton);
        final LinearLayout.LayoutParams shutterCellLp =
                new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f);
        deck.addView(shutterCell, shutterCellLp);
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
        final LinearLayout.LayoutParams cartLp =
                new LinearLayout.LayoutParams((int) dp(skin.deckRightDp()),
                        (int) dp(skin.deckHeightDp()));
        cartLp.leftMargin = (int) dp(10);
        deck.addView(cartridgeView, cartLp);
        final LinearLayout.LayoutParams deckLp =
                new LinearLayout.LayoutParams(-1,
                        (int) dp(skin.deckHeightDp()));
        mainCol.addView(deck, deckLp);

        // --- overlays: film drawer + settings sheet ---
        filmDrawer = new FilmDrawerView(this);
        filmDrawer.setSkin(skin);
        filmDrawer.setOnFilmPickListener(stock -> selectFilm(stock, true));
        root.addView(filmDrawer, new FrameLayout.LayoutParams(-1, -1));

        settingsSheet = new FrameLayout(this);
        settingsSheet.setVisibility(View.GONE);
        settingsDim = new View(this);
        settingsDim.setBackgroundColor(0x9E0A0C12);
        settingsDim.setAlpha(0f);
        settingsDim.setOnClickListener(v -> toggleSettingsPanel());
        settingsSheet.addView(settingsDim, new FrameLayout.LayoutParams(
                -1, -1));
        settingsScroll = new android.widget.ScrollView(this);
        final int maxSheetH = (int) (getResources().getDisplayMetrics()
                .heightPixels * 0.82f);
        final FrameLayout.LayoutParams scrollLp = new FrameLayout.LayoutParams(
                -1, maxSheetH, Gravity.BOTTOM);
        settingsSheet.addView(settingsScroll, scrollLp);
        settingsContent = new LinearLayout(this);
        settingsContent.setOrientation(LinearLayout.VERTICAL);
        settingsScroll.addView(settingsContent,
                new android.widget.ScrollView.LayoutParams(-1, -2));
        root.addView(settingsSheet, new FrameLayout.LayoutParams(-1, -1));

        applySystemBars();
        applySkinLayout();
        root.requestApplyInsets();
        setContentView(root);
    }

    /** Size the viewfinder housing to the preview's aspect, so the frame
     *  hugs the preview with no empty bands inside it. The aspect is the
     *  real preview size once the camera opens (4:3 default before
     *  that). No-op until the housing has been measured. */
    private void layoutHousing() {
        if (finderHousing == null) return;
        final int w = finderHousing.getWidth();
        if (w <= 0) return;
        final float pad = dp(5) * 2f;
        float aw = 4f;
        float ah = 3f;
        if (previewSize != null && previewSize.getWidth() > 0
                && previewSize.getHeight() > 0) {
            aw = previewSize.getWidth();
            ah = previewSize.getHeight();
        }
        final int h = (int) ((w - pad) * ah / aw + pad);
        final FrameLayout.LayoutParams lp =
                (FrameLayout.LayoutParams) finderHousing.getLayoutParams();
        if (lp.height != h) {
            lp.height = h;
            finderHousing.setLayoutParams(lp);
        }
    }

    /** A small state pill on the viewfinder (prototype: dark pill, 10sp
     *  bold, 6dp radius, padding 2/8). */
    private TextView pillText(String text, int bg, int fg) {
        final TextView pill = new TextView(this);
        pill.setText(text);
        pill.setTextSize(10);
        pill.setTypeface(null, android.graphics.Typeface.BOLD);
        pill.setTextColor(fg);
        pill.setPadding((int) dp(8), (int) dp(2), (int) dp(8), (int) dp(2));
        final GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(bg);
        pillBg.setCornerRadius(dp(6));
        pill.setBackground(pillBg);
        return pill;
    }

    /** Tint the system bars to the body colour so the OS status bar reads
     *  as the prototype's safe-status-bar row (same colour as the body,
     *  light icons). The bars are only TINTED here -- the actual
     *  clearance comes from the insets listener in buildUi: targetSdk 36
     *  enforces edge-to-edge, so without that padding the top bar would
     *  sit under the status bar. */
    private void applySystemBars() {
        try {
            getWindow().setStatusBarColor(skin.body);
            getWindow().setNavigationBarColor(skin.body);
            final View decor = getWindow().getDecorView();
            int flags = decor.getSystemUiVisibility();
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            decor.setSystemUiVisibility(flags);
        } catch (Throwable ignored) {
        }
    }

    /** Lay out the shutter for the current chassis (capsule: full-width
     *  capsule 62dp; toy-dial: 68x68 disc) and size the deck. Called from
     *  buildUi and from applySkin. */
    private void applySkinLayout() {
        if (shutterButton == null || deckView == null) return;
        final boolean circle = skin.shutterIsCircle();
        final int deckH = (int) dp(skin.deckHeightDp());
        deckView.getLayoutParams().height = deckH;
        deckView.requestLayout();
        final LinearLayout.LayoutParams lp =
                (LinearLayout.LayoutParams) shutterButton.getLayoutParams();
        if (circle) {
            final int s = (int) dp(skin.toyShutterDp());
            lp.width = s;
            lp.height = s;
        } else {
            lp.width = LayoutParams.MATCH_PARENT;
            lp.height = (int) dp(skin.deckHeightDp());
        }
        shutterButton.setLayoutParams(lp);
        if (rollStatusView != null) {
            final LinearLayout.LayoutParams rlp =
                    (LinearLayout.LayoutParams) rollStatusView.getLayoutParams();
            rlp.width = (int) dp(skin.deckLeftDp());
            rlp.height = deckH;
            rollStatusView.setLayoutParams(rlp);
        }
        if (cartridgeView != null) {
            final LinearLayout.LayoutParams clp =
                    (LinearLayout.LayoutParams) cartridgeView.getLayoutParams();
            clp.width = (int) dp(skin.deckRightDp());
            clp.height = deckH;
            cartridgeView.setLayoutParams(clp);
        }
    }

    /** A hardware-styled text button: rounded panel colour, groove border,
     *  skin text. Used for the settings button and the settings-panel
     *  chips. */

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
        // Viewfinder pills: engine + film (top-left), blind mode
        // (top-right, realistic only).
        if (vfEnginePill != null) {
            vfEnginePill.setText(FilmRollStore.getEngine(this)
                    == FilmRollStore.ENGINE_FOTUFILM ? "FOTUFILM" : "SPEKTRALAB");
        }
        if (vfFilmPill != null) {
            vfFilmPill.setText(info == null ? ""
                    : info.name.toUpperCase(java.util.Locale.US));
        }
        if (vfBlindPill != null) {
            vfBlindPill.setVisibility(realisticMode ? View.VISIBLE : View.GONE);
        }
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
            rollStatusView.setRoll("无卷");
            shutterButton.setEnabled(false);
            if (!rendering) setStatus("没有胶卷，去胶卷页装一卷。");
            return;
        }
        rollStatusView.setRoll(currentRoll.currentCount + "/" + currentRoll.size);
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
    /** Load the last finished photo's thumbnail into the roll window, on a
     *  worker thread. Skips when the Uri has not changed since the last
     *  load; a stale load (a newer photo arrived first) never overwrites
     *  the newer thumbnail. Also refreshes the shot-count badge. */
    private void loadLastThumbnail() {
        rollStatusView.setShotCount(CameraSettings.getShotCount(this));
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
                    FilmBoxArt.isoLine(id, false),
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

    // ------------------------------------------------------------------
    // Phase 3: shooting controls. The dial, the switches and the chips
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
    /** Bring every control in line with the stored settings and the
     *  device caps (readCaps). Called on entry, after the camera opens,
     *  and after any control changes. In manual exposure the AE-only
     *  controls (exposure compensation, flash, metering) stay visible but
     *  read "手动" and do nothing when tapped: hiding them would look
     *  like the row broke. */
    private void syncAllControls() {
        if (flashButton == null || evDial == null) return;
        final boolean manual = CameraSettings.isManual(this);
        // Flash pill: label + enabled (manual exposure disables it).
        final int flash = CameraSettings.getFlash(this);
        flashButton.setText(flash == CameraSettings.FLASH_AUTO ? "闪光·自动"
                : flash == CameraSettings.FLASH_ON ? "闪光·开" : "闪光·关");
        flashButton.setEnabled(!manual);
        flashButton.setAlpha(manual ? 0.45f : 1f);
        // Engine toggle: hidden when the Fotufilm catalog is empty.
        final boolean hasFotu = fotuStocks != null && !fotuStocks.isEmpty();
        engineSwitch.setVisibility(hasFotu ? View.VISIBLE : View.GONE);
        engineSwitch.setPosition(
                FilmRollStore.getEngine(this) == FilmRollStore.ENGINE_FOTUFILM
                        ? 1 : 0, false);
        // EV dial: value + manual state.
        evDial.setEv(CameraSettings.getEv(this));
        evDial.setManual(manual);
        if (evReadout != null) {
            evReadout.setText(manual ? "手动曝光" : formatEv(evDial.getEv()));
        }
        // Lens strip.
        lensStrip.setPosition(lensPosition(CameraSettings.getLens(this)), false);
        // Overlay: grid + level.
        overlayView.setGridMode(CameraSettings.getGrid(this));
        overlayView.setLevelEnabled(CameraSettings.getLevel(this));
        // Fast capture: shutter + cartridge skip their animations.
        final boolean fast = CameraSettings.getFastCapture(this);
        shutterButton.setFastCapture(fast);
        cartridgeView.setFast(fast);
        filmInfos = filmInfosForEngine();
        updateLevelSensor();
        syncSettingsPanel();
    }

    private int lensPosition(String lens) {
        if (CameraSettings.LENS_WIDE.equals(lens)) return 0;
        if (CameraSettings.LENS_TELE.equals(lens)) return 2;
        return 1;
    }

    /** Apply a skin everywhere: save it, re-tint the page, re-lay out
     *  the shutter/deck for the chassis, re-tint the system bars, and
     *  rebuild the settings sheet if it is already built. */
    private void applySkin(CameraSkin next) {
        skin = next;
        skin.save(this);
        rootView.setBackgroundColor(skin.body);
        applySystemBars();
        applySkinLayout();
        if (finderHousing != null) {
            final GradientDrawable housingBg = new GradientDrawable();
            housingBg.setColor(skin.well);
            housingBg.setCornerRadius(dp(22));
            housingBg.setStroke((int) Math.max(1f, dp(1)), skin.border);
            finderHousing.setBackground(housingBg);
        }
        if (previewView != null) previewView.invalidate();
        if (evReadout != null) {
            evReadout.setTextColor(skin.accentSecondary);
            final GradientDrawable readoutBg = new GradientDrawable();
            readoutBg.setColor(skin.well);
            readoutBg.setCornerRadius(dp(6));
            evReadout.setBackground(readoutBg);
        }
        if (statusText != null) statusText.setTextColor(skin.textDim);
        if (overlayView != null) overlayView.setSkin(skin);
        if (evDial != null) evDial.setSkin(skin);
        if (flashButton != null) {
            flashButton.setSkin(skin);
            flashButton.setTextColor(skin.text);
        }
        if (engineSwitch != null) engineSwitch.setSkin(skin);
        if (lensStrip != null) lensStrip.setSkin(skin);
        if (settingsButton != null) {
            settingsButton.setSkin(skin);
            settingsButton.setTextColor(skin.text);
        }
        if (shutterButton != null) shutterButton.setSkin(skin);
        if (rollStatusView != null) rollStatusView.setSkin(skin);
        if (cartridgeView != null) cartridgeView.setSkin(skin);
        if (filmDrawer != null) filmDrawer.setSkin(skin);
        if (settingsBuilt) {
            buildSettingsPanelContent();
            syncSettingsPanel();
        }
        syncAllControls();
        refreshRollUi();
    }

    /** "±0.0 EV" / "+0.3 EV" / "-0.6 EV" (prototype formatEv). */
    private static String formatEv(float ev) {
        if (Math.abs(ev) < 0.01f) return "±0.0 EV";
        return String.format(java.util.Locale.US, "%s%.1f EV",
                ev > 0 ? "+" : "", ev);
    }

    /** Cycle the flash pill: 关 -> 自动 -> 开 -> 关. */
    private void cycleFlash() {
        final int current = CameraSettings.getFlash(this);
        final int next = current == CameraSettings.FLASH_OFF
                ? CameraSettings.FLASH_AUTO
                : current == CameraSettings.FLASH_AUTO
                        ? CameraSettings.FLASH_ON : CameraSettings.FLASH_OFF;
        setFlash(next);
    }

    /** Show or hide the settings bottom sheet (dim fades, sheet slides
     *  up 0.28s). The film drawer is dismissed first, so only one sheet
     *  is ever open. */
    private void toggleSettingsPanel() {
        if (settingsSheet == null) return;
        if (settingsSheet.getVisibility() == View.VISIBLE) {
            settingsDim.animate().alpha(0f).setDuration(200).start();
            settingsScroll.animate().translationY(settingsScroll.getHeight())
                    .setDuration(200)
                    .setInterpolator(new DecelerateInterpolator())
                    .withEndAction(() -> settingsSheet.setVisibility(View.GONE))
                    .start();
            return;
        }
        if (filmDrawer != null && filmDrawer.isShowing()) filmDrawer.hide();
        if (!settingsBuilt) buildSettingsPanelContent();
        syncSettingsPanel();
        settingsSheet.setVisibility(View.VISIBLE);
        settingsDim.setAlpha(0f);
        settingsDim.animate().alpha(1f).setDuration(200).start();
        settingsScroll.post(() -> {
            settingsScroll.setTranslationY(settingsScroll.getHeight());
            settingsScroll.animate().translationY(0f).setDuration(280)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        });
    }

    /** Build the settings sheet content (once, then rebuilt on a skin
     *  change). Header + four toggle rows + theme grid + chassis grid +
     *  pro controls + close buttons. */
    private void buildSettingsPanelContent() {
        settingsContent.removeAllViews();
        // Sheet background: body colour, 28dp top corners, 1.5px light
        // hairline on top.
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(skin.body);
        final float r = dp(28);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        bg.setStroke((int) Math.max(1f, dp(1.5f)), skin.border);
        settingsScroll.setBackground(bg);
        settingsContent.setPadding((int) dp(18), (int) dp(14),
                (int) dp(18), (int) dp(26));

        // Header: title + subtitle + "完成" pill.
        final LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
        final TextView title = new TextView(this);
        title.setText("相机硬件设置");
        title.setTextSize(16);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(skin.text);
        titleCol.addView(title);
        final TextView sub = new TextView(this);
        sub.setText("取景辅助 · 拟真胶卷 · 双层皮肤模具");
        sub.setTextSize(11);
        sub.setTextColor(skin.textDim);
        titleCol.addView(sub);
        header.addView(titleCol);
        final TactilePillButton done = new TactilePillButton(this);
        done.setSkin(skin);
        done.setText("完成");
        done.setTextSize(12);
        done.setTypeface(null, android.graphics.Typeface.BOLD);
        done.setTextColor(skin.text);
        done.setPadding((int) dp(12), (int) dp(6), (int) dp(12), (int) dp(6));
        done.setOnClickListener(v -> toggleSettingsPanel());
        header.addView(done);
        settingsContent.addView(header);
        final LinearLayout.LayoutParams headerLp =
                new LinearLayout.LayoutParams(-1, -2);
        headerLp.bottomMargin = (int) dp(12);
        header.setLayoutParams(headerLp);

        // Toggle rows: grid / level / realistic / fast capture.
        gridSwitch = new HwSwitchView(this);
        gridSwitch.setSkin(skin);
        gridSwitch.setOnCheckedChangeListener(on ->
                CameraSettings.setGrid(this, on
                        ? CameraOverlayView.GRID_THIRDS
                        : CameraOverlayView.GRID_OFF));
        settingsContent.addView(settingRow("九宫格辅助线",
                "取景框显示三分构图参考线", gridSwitch));
        levelSwitch = new HwSwitchView(this);
        levelSwitch.setSkin(skin);
        levelSwitch.setOnCheckedChangeListener(on ->
                CameraSettings.setLevel(this, on));
        settingsContent.addView(settingRow("水平仪指示线",
                "显示地平线基准与横滚角度", levelSwitch));
        realisticSwitch = new HwSwitchView(this);
        realisticSwitch.setSkin(skin);
        realisticSwitch.setOnCheckedChangeListener(this::setRealistic);
        settingsContent.addView(settingRow("拟真胶卷模式（盲拍）",
                "隐藏实时成片预览，改为 36 张卷数计数与剪片", realisticSwitch));
        fastCaptureSwitch = new HwSwitchView(this);
        fastCaptureSwitch.setSkin(skin);
        fastCaptureSwitch.setOnCheckedChangeListener(this::setFastCapture);
        settingsContent.addView(settingRow("极速抓拍",
                "开：跳过快门下陷与切卷滑动画，抓拍更快。", fastCaptureSwitch));

        // Theme grid (2 columns).
        settingsContent.addView(sectionLabel("机身色彩主题（Color Theme）"));
        themeButtonRow = new LinearLayout(this);
        themeButtonRow.setOrientation(LinearLayout.HORIZONTAL);
        for (CameraSkin.Theme theme : CameraSkin.Theme.values()) {
            themeButtonRow.addView(buildThemeChip(theme),
                    new LinearLayout.LayoutParams(0, -2, 1f));
        }
        settingsContent.addView(themeButtonRow);

        // Chassis grid (2 columns).
        settingsContent.addView(sectionLabel("特殊机身模具（Hardware Chassis）"));
        chassisButtonRow = new LinearLayout(this);
        chassisButtonRow.setOrientation(LinearLayout.HORIZONTAL);
        for (CameraSkin.Chassis chassis : CameraSkin.Chassis.values()) {
            chassisButtonRow.addView(buildChassisChip(chassis),
                    new LinearLayout.LayoutParams(0, -2, 1f));
        }
        settingsContent.addView(chassisButtonRow);

        // Pro controls (detail pass, kept): metering + WB + shutter + ISO.
        settingsContent.addView(sectionLabel("专业控制"));
        meteringRow = new LinearLayout(this);
        meteringRow.setOrientation(LinearLayout.HORIZONTAL);
        settingsContent.addView(meteringRow);
        wbChipRow = chipSection("白平衡");
        shutterChipRow = chipSection("快门");
        isoChipRow = chipSection("ISO");

        // Close buttons: "关闭面板" + "关闭相机".
        final TactilePillButton closePanel = new TactilePillButton(this);
        closePanel.setSkin(skin);
        closePanel.setText("关闭面板");
        closePanel.setTextSize(13);
        closePanel.setTypeface(null, android.graphics.Typeface.BOLD);
        closePanel.setTextColor(skin.text);
        closePanel.setGravity(Gravity.CENTER);
        closePanel.setPadding(0, (int) dp(10), 0, (int) dp(10));
        closePanel.setOnClickListener(v -> toggleSettingsPanel());
        final LinearLayout.LayoutParams closeLp =
                new LinearLayout.LayoutParams(-1, -2);
        closeLp.topMargin = (int) dp(16);
        settingsContent.addView(closePanel, closeLp);
        final TactilePillButton closeCamera = new TactilePillButton(this);
        closeCamera.setSkin(skin);
        closeCamera.setText("关闭相机");
        closeCamera.setTextSize(13);
        closeCamera.setTypeface(null, android.graphics.Typeface.BOLD);
        closeCamera.setTextColor(skin.text);
        closeCamera.setGravity(Gravity.CENTER);
        closeCamera.setPadding(0, (int) dp(10), 0, (int) dp(10));
        closeCamera.setOnClickListener(v -> finish());
        final LinearLayout.LayoutParams closeCamLp =
                new LinearLayout.LayoutParams(-1, -2);
        closeCamLp.topMargin = (int) dp(8);
        settingsContent.addView(closeCamera, closeCamLp);

        settingsBuilt = true;
        rebuildSettingsChips();
    }

    /** One settings row: title + description on the left, a control on
     *  the right. Well background, 16dp radius, 12dp padding. */
    private LinearLayout settingRow(String title, String desc, View control) {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding((int) dp(12), (int) dp(12), (int) dp(12), (int) dp(12));
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(skin.well);
        bg.setCornerRadius(dp(16));
        row.setBackground(bg);
        final LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
        final TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextSize(12);
        titleView.setTypeface(null, android.graphics.Typeface.BOLD);
        titleView.setTextColor(skin.text);
        textCol.addView(titleView);
        final TextView descView = new TextView(this);
        descView.setText(desc);
        descView.setTextSize(10);
        descView.setTextColor(skin.textDim);
        textCol.addView(descView);
        row.addView(textCol);
        row.addView(control);
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = (int) dp(10);
        row.setLayoutParams(lp);
        return row;
    }

    /** A section label inside the settings sheet. */
    private TextView sectionLabel(String text) {
        final TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(12);
        label.setTypeface(null, android.graphics.Typeface.BOLD);
        label.setTextColor(skin.text);
        label.setAlpha(0.85f);
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = (int) dp(8);
        lp.bottomMargin = (int) dp(8);
        label.setLayoutParams(lp);
        return label;
    }

    /** One theme chip: a swatch circle (body + accent) + name + desc.
     *  The selected chip carries a 1.5px accent-secondary ring. */
    private View buildThemeChip(CameraSkin.Theme theme) {
        final LinearLayout chip = new LinearLayout(this);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding((int) dp(10), (int) dp(10), (int) dp(10), (int) dp(10));
        chip.setTag(theme);
        chip.setClickable(true);
        final View swatch = new View(this);
        final GradientDrawable swatchBg = new GradientDrawable();
        swatchBg.setShape(GradientDrawable.OVAL);
        final CameraSkin s = CameraSkin.of(theme, skin.chassis);
        swatchBg.setColor(s.accent);
        swatchBg.setStroke((int) Math.max(1f, dp(1)), s.body);
        swatch.setBackground(swatchBg);
        final LinearLayout.LayoutParams swatchLp =
                new LinearLayout.LayoutParams((int) dp(20), (int) dp(20));
        swatchLp.rightMargin = (int) dp(10);
        chip.addView(swatch, swatchLp);
        final LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        final TextView name = new TextView(this);
        name.setText(CameraSkin.themeLabel(theme));
        name.setTextSize(12);
        name.setTypeface(null, android.graphics.Typeface.BOLD);
        name.setTextColor(skin.text);
        textCol.addView(name);
        final TextView desc = new TextView(this);
        desc.setText(theme == CameraSkin.Theme.HAZE ? "默认石板灰+亮粉"
                : theme == CameraSkin.Theme.FOREST ? "墨绿+奶油+橙拨杆"
                : theme == CameraSkin.Theme.LEICA_CLASSIC ? "旁轴炭黑+红标"
                : "石墨黑+柯达金");
        desc.setTextSize(10);
        desc.setTextColor(skin.textDim);
        textCol.addView(desc);
        chip.addView(textCol);
        chip.setOnClickListener(v -> applySkin(
                CameraSkin.of((CameraSkin.Theme) v.getTag(), skin.chassis)));
        return chip;
    }

    /** One chassis chip: name + desc. */
    private View buildChassisChip(CameraSkin.Chassis chassis) {
        final LinearLayout chip = new LinearLayout(this);
        chip.setOrientation(LinearLayout.VERTICAL);
        chip.setPadding((int) dp(10), (int) dp(10), (int) dp(10), (int) dp(10));
        chip.setTag(chassis);
        chip.setClickable(true);
        final TextView name = new TextView(this);
        name.setText(CameraSkin.chassisLabel(chassis) + "机身");
        name.setTextSize(12);
        name.setTypeface(null, android.graphics.Typeface.BOLD);
        name.setTextColor(skin.text);
        chip.addView(name);
        final TextView desc = new TextView(this);
        desc.setText(chassis == CameraSkin.Chassis.CAPSULE
                ? "宽胶囊快门 · 紧凑顶栏" : "圆形实体键 · 水平仪测试");
        desc.setTextSize(10);
        desc.setTextColor(skin.textDim);
        chip.addView(desc);
        chip.setOnClickListener(v -> applySkin(
                CameraSkin.of(skin.theme,
                        (CameraSkin.Chassis) v.getTag())));
        return chip;
    }

    /** A chip section in the settings sheet: a label + a horizontally
     *  scrollable chip row. Returns the row; the caller keeps it to
     *  rebuild / re-sync the chips. */
    private LinearLayout chipSection(String label) {
        settingsContent.addView(sectionLabel(label));
        final HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        scroll.addView(row, new HorizontalScrollView.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        settingsContent.addView(scroll, new LinearLayout.LayoutParams(
                -1, LayoutParams.WRAP_CONTENT));
        return row;
    }

    /** Sync the settings sheet controls to the stored settings. No-op
     *  until the sheet is built. */
    private void syncSettingsPanel() {
        if (!settingsBuilt) return;
        gridSwitch.setOn(CameraSettings.getGrid(this)
                != CameraOverlayView.GRID_OFF, false);
        levelSwitch.setOn(CameraSettings.getLevel(this), false);
        realisticSwitch.setOn(realisticMode, false);
        fastCaptureSwitch.setOn(CameraSettings.getFastCapture(this), false);
        syncSkinButtons();
        final String sig = chipCapsSignature();
        if (!sig.equals(chipCapsSignature)) rebuildSettingsChips();
        syncChipRow(meteringRow, CameraSettings.getMetering(this));
        syncChipRow(wbChipRow, CameraSettings.getWb(this));
        syncChipRow(shutterChipRow, CameraSettings.getShutterNs(this));
        syncChipRow(isoChipRow, CameraSettings.getIso(this));
    }

    /** Style the theme / chassis chips by whether their tag is the
     *  current skin (selected: 1.5px accent-secondary ring). */
    private void syncSkinButtons() {
        if (themeButtonRow == null || chassisButtonRow == null) return;
        for (int i = 0; i < themeButtonRow.getChildCount(); i++) {
            final View chip = themeButtonRow.getChildAt(i);
            styleSkinChip(chip, chip.getTag() == skin.theme);
        }
        for (int i = 0; i < chassisButtonRow.getChildCount(); i++) {
            final View chip = chassisButtonRow.getChildAt(i);
            styleSkinChip(chip, chip.getTag() == skin.chassis);
        }
    }

    private void styleSkinChip(View chip, boolean selected) {
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(skin.surface);
        bg.setCornerRadius(dp(16));
        bg.setStroke(selected ? (int) dp(1.5f) : (int) Math.max(1f, dp(1)),
                selected ? skin.accentSecondary : skin.border);
        chip.setBackground(bg);
    }

    /** A signature of the device caps the chips depend on; when it
     *  changes (a lens switch re-reads the caps) the chips rebuild. */
    private String chipCapsSignature() {
        return (awbModes == null ? 0 : awbModes.length) + "|"
                + exposureRange + "|" + isoRange + "|"
                + canMeterRegions + "|" + manualSensor;
    }

    /** Rebuild the pro-control chip rows from the device caps. */
    private void rebuildSettingsChips() {
        if (!settingsBuilt) return;
        meteringRow.removeAllViews();
        if (canMeterRegions) {
            addChip(meteringRow, "矩阵", CameraSettings.METERING_MATRIX,
                    v -> setMetering((Integer) v));
            addChip(meteringRow, "中央重点", CameraSettings.METERING_CENTER,
                    v -> setMetering((Integer) v));
            addChip(meteringRow, "点", CameraSettings.METERING_SPOT,
                    v -> setMetering((Integer) v));
        }
        wbChipRow.removeAllViews();
        if (awbModes != null) {
            for (int mode : CameraSettings.WB_OPTIONS) {
                if (!containsInt(awbModes, mode)) continue;
                addChip(wbChipRow, CameraSettings.wbLabel(mode), mode,
                        v -> setWb((Integer) v));
            }
        }
        shutterChipRow.removeAllViews();
        isoChipRow.removeAllViews();
        if (manualSensor) {
            addChip(shutterChipRow, "自动", CameraSettings.SHUTTER_AUTO,
                    v -> setShutterNs((Long) v));
            for (long ns : CameraSettings.SHUTTER_OPTIONS_NS) {
                if (!inRange(exposureRange, ns)) continue;
                addChip(shutterChipRow, CameraSettings.shutterLabel(ns), ns,
                        v -> setShutterNs((Long) v));
            }
            addChip(isoChipRow, "自动", CameraSettings.ISO_AUTO,
                    v -> setIso((Integer) v));
            for (int iso : CameraSettings.ISO_OPTIONS) {
                if (!inRangeInt(isoRange, iso)) continue;
                addChip(isoChipRow, String.valueOf(iso), iso,
                        v -> setIso((Integer) v));
            }
        }
        chipCapsSignature = chipCapsSignature();
    }

    /** One chip callback: the chip's tag carries its value. */
    private interface ChipCallback {
        void onChip(Object value);
    }

    private void addChip(LinearLayout row, String label, Object value,
                         ChipCallback callback) {
        final TactilePillButton chip = new TactilePillButton(this);
        chip.setSkin(skin);
        chip.setText(label);
        chip.setTextSize(12);
        chip.setTextColor(skin.text);
        chip.setGravity(Gravity.CENTER);
        chip.setTag(value);
        chip.setPadding((int) dp(12), (int) dp(8), (int) dp(12), (int) dp(8));
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                        (int) dp(34));
        lp.rightMargin = (int) dp(8);
        chip.setLayoutParams(lp);
        chip.setOnClickListener(v -> callback.onChip(v.getTag()));
        row.addView(chip);
    }

    /** Style a chip row's chips by whether their tag is the current value. */
    private void syncChipRow(LinearLayout row, Object current) {
        if (row == null) return;
        for (int i = 0; i < row.getChildCount(); i++) {
            final View child = row.getChildAt(i);
            if (!(child instanceof TactilePillButton)) continue;
            final TactilePillButton chip = (TactilePillButton) child;
            final boolean selected = current != null
                    && current.equals(chip.getTag());
            chip.setAccentFill(selected);
            chip.setTextColor(selected ? skin.shutterText : skin.text);
        }
    }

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
        if (evReadout != null) evReadout.setText(formatEv(v));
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
        syncAllControls();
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
        syncSettingsPanel();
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
        startCamera();
    }

    private void setEngine(int engine) {
        if (engine == FilmRollStore.ENGINE_FOTUFILM
                && (fotuStocks == null || fotuStocks.isEmpty())) {
            Toast.makeText(getApplicationContext(),
                    "这台设备没有 Fotufilm 胶片，无法切换。",
                    Toast.LENGTH_SHORT).show();
            syncAllControls();
            return;
        }
        FilmRollStore.setEngine(this, engine);
        filmInfos = filmInfosForEngine();
        final String fallback = fotuFallback();
        selectedFilm = FilmRollStore.getActiveFilmPreset(this, fallback);
        selectedPaper = FilmPresets.byFilm(selectedFilm).printStock;
        Toast.makeText(getApplicationContext(),
                engine == FilmRollStore.ENGINE_FOTUFILM
                        ? "引擎：Fotufilm" : "引擎：SpektraLab",
                Toast.LENGTH_SHORT).show();
        syncAllControls();
        refreshRollUi();
    }

    private void setRealistic(boolean on) {
        realisticMode = on;
        FilmRollStore.setRealisticMode(this, on);
        Toast.makeText(getApplicationContext(),
                on ? "拟真胶卷模式：开" : "拟真胶卷模式：关",
                Toast.LENGTH_SHORT).show();
        syncAllControls();
        refreshRollUi();
    }

    private void setFastCapture(boolean on) {
        CameraSettings.setFastCapture(this, on);
        shutterButton.setFastCapture(on);
        cartridgeView.setFast(on);
        syncSettingsPanel();
    }

    private void updateLevelSensor() {
        if (sensorManager == null || accelerometer == null
                || overlayView == null) return;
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
        if (settingsSheet != null
                && settingsSheet.getVisibility() == View.VISIBLE) {
            toggleSettingsPanel();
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
                // Polish: the housing follows the real preview aspect,
                // so the frame hugs the preview with no empty bands.
                finderHousing.post(() -> layoutHousing());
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
                // deck's thumbnail window can show it, and count it for
                // the window's badge.
                CameraSettings.setLastFinishedUri(
                        CameraActivity.this, finished.toString());
                CameraSettings.setShotCount(CameraActivity.this,
                        CameraSettings.getShotCount(CameraActivity.this) + 1);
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
