package app.spektralab;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.Outline;
import android.view.ViewOutlineProvider;
import android.widget.GridLayout;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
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
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.DngCreator;
import android.hardware.camera2.MultiResolutionImageReader;
import android.hardware.camera2.params.MultiResolutionStreamConfigurationMap;
import android.hardware.camera2.params.MultiResolutionStreamInfo;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.ExifInterface;
import android.media.Image;
import android.media.ImageReader;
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
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.OrientationEventListener;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup.LayoutParams;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import app.spektralab.engine.FotuFilm;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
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
    /** The file picker result for a workshop skin import
     *  (ACTION_OPEN_DOCUMENT, application/json). */
    private static final int REQUEST_IMPORT_SKIN = 9001;

    /** The skin list container in the settings sheet: a vertical list
     *  of rows (built-ins first, then installed workshop skins),
     *  rebuilt whenever the sheet opens or the list changes. */
    private LinearLayout skinListContainer;
    /** The "我的自定义" drawer rows container in the settings sheet
     *  (one row per saved custom slot + the "新建自定义" row),
     *  rebuilt with the skin list. */
    private LinearLayout slotListContainer;
    /** Whether the custom-slots drawer is expanded (default true). */
    private boolean slotExpanded = true;
    /** The shutter-pattern rows container in the settings sheet. */
    private LinearLayout shutterPatternContainer;
    /** The slot editor sheet (new / edit a custom slot): four colour
     *  rows bound to the working copy below. */
    private M3SheetView slotEditorSheet;
    private LinearLayout slotEditorRowsContainer;
    /** The slot editor's working copy of the four colours
     *  (TactileTheme.CUSTOM_KEYS order). Saved only when the
     *  editor's "完成" is tapped. */
    private int[] slotEditorColors;
    /** The slot being edited, or null for a new slot. */
    private String slotEditorId;
    /** The colour picker sheet: HSV board + hex input. It edits one
     *  colour at a time -- the slot editor's working copy when
     *  colorPickerForSlot is true. */
    private M3SheetView colorPickerSheet;
    private HsvColorPickerView colorPickerView;
    /** The picker preview swatch background (setColor to update). */
    private GradientDrawable colorPickerPreviewBg;
    private EditText colorPickerHex;
    /** Which colour the picker is editing (0..3), or -1. */
    private int colorPickerIndex = -1;
    /** True while the picker edits the slot editor's working copy. */
    private boolean colorPickerForSlot = false;

    /** Phase 2 linkage: the result extra carrying the finished photo's album
     *  Uri back to MainActivity, which opens it in the editor. Realistic
     *  mode sets no result (nothing is developed yet). */
    public static final String EXTRA_FINISHED_URI = "finishedUri";
    /** The film the shot was taken on (a SpektraLab id or a "fotu:" id),
     *  returned with the finished photo so the home editor can adopt
     *  the same film instead of filing the shot as a fresh original. */
    public static final String EXTRA_FILM = "film";
    /** The paper/base (SpektraLab) or medium (Fotufilm) the shot was
     *  rendered on, returned with the finished photo. */
    public static final String EXTRA_PAPER = "paper";
    /** True when the returned paper followed the film (auto); false
     *  when the user picked it by hand. The home editor needs this so
     *  an auto paper does not turn into a manual pick on arrival. */
    public static final String EXTRA_PAPER_AUTO = "paper_auto";

    private static final SparseIntArray ORIENTATIONS = new SparseIntArray();

    static {
        ORIENTATIONS.append(Surface.ROTATION_0, 90);
        ORIENTATIONS.append(Surface.ROTATION_90, 0);
        ORIENTATIONS.append(Surface.ROTATION_180, 270);
        ORIENTATIONS.append(Surface.ROTATION_270, 180);
    }

    private AutoFitTextureView previewView;
    /** Transient capture states ("拍摄中…", "渲染中…", failures) as a
     *  small dark pill overlaid at the bottom of the viewfinder. The
     *  prototype has no status line under the viewfinder, so the idle
     *  "取景中" text is gone; the roll states live in the preview
     *  window now. */
    private TextView statusPill;
    /** Phase 6 (D3): persistent low-storage strip under the top bar. */
    private TextView storageBanner;

    /** Phase 4 tactile camera page. Top bar: flash slider | engine
     *  switch | gear button. Viewfinder: housing + rounded screen +
     *  one film badge + level/grid overlay + flash feedback. EV:
     *  stylized label + value + tick dial. Zoom: 30dp segmented
     *  ratios + a shutter-speed button that cycles the speeds.
     *  Bottom deck: preview window | physical shutter | film window.
     *  Sheets: settings + film drawer, both M3SheetView. */
    private TactileTheme theme;
    private TactileShutterView shutterView;
    private TactilePreviewView previewWindow;
    private TactileFilmWindowView filmWindow;
    private EvDialView evDial;
    private TextView evReadout;
    /** The top control bar and the EV label, kept as fields so
     *  retintPage can give them the Console 2001 carbon bar /
     *  engraved-label treatment without moving any control. */
    private LinearLayout topBarView;
    private TextView evLabelView;
    private TactileFlashSliderView flashSlider;
    private TactileEngineSwitchView engineSwitch;
    private M3SegmentedView zoomSwitch;
    /** Front/rear flip button: sits in the focal row beside the
     *  shutter-speed rectangle, whose width is squeezed to make
     *  room so the segment buttons keep their width. GONE until
     *  resolveZoomLenses finds a front camera distinct from rear. */
    private TextView flipButton;
    /** Full-screen white fill-light overlay for front shots with the
     *  flash on/auto and no front flash unit (see showScreenFill).
     *  Alpha 0 except during the still's metering + capture. */
    private View screenFillView;
    private TactileGearButton settingsButton;
    private CameraOverlayView overlayView;
    /** The viewfinder housing (tactile card, 22dp radius) -- a field,
     *  not a local, so applyTheme can re-tint it when the skin
     *  changes. */
    private FrameLayout finderHousing;
    /** The flexible container the housing is centred in (weight 1): it
     *  takes the leftover height between the top bar and the EV section,
     *  so the housing -- sized to the preview aspect, not stretched --
     *  sits centred instead of filling the whole middle with grey. */
    private FrameLayout housingContainer;
    /** The viewfinder's single compact badge ("SPEKTRALAB · PORTRA
     *  400", 10sp), top-left, per the prototype. */
    private TextView vfBadge;
    private View flashView;
    private M3SheetView settingsSheet;
    private M3SheetView filmSheet;
    /** The film sheet's scroll view, kept so a film tap can rebuild the
     *  sheet without losing the scroll position. */
    private android.widget.ScrollView filmSheetScroll;
    /** The paper/base sheet, opened from the film sheet's paper row. */
    private M3SheetView paperSheet;
    private View rootView;
    /** S-27: the no-permission panel. When the camera permission is
     *  permanently denied (or the user dismissed the settings sheet),
     *  the page used to sit empty with no way back in -- the only
     *  retry was leaving and re-entering. This panel stays on the
     *  page while the permission is missing, with both ways back:
     *  the settings entry and a fresh request. */
    private View permissionPanel;
    private LinearLayout deckView;
    // Retro-hardware layout (Console 2001 / Cream Console): extra
    // chrome around the same controls, shown only on those presets.
    private LinearLayout mainColView;
    private LinearLayout wordmarkBar;
    private TextView wordmarkText;
    private TextView wordmarkTag;
    private View wordmarkLed;
    private LinearLayout controlsPlate;
    private LinearLayout controlsLabels;
    private LinearLayout evPlate;
    private LinearLayout evRowView;
    private LinearLayout evBadgeView;
    private LinearLayout evMainCol;
    private LinearLayout evScaleRow;
    private TextView evMinusButton;
    private TextView evPlusButton;
    private LinearLayout focalPlate;
    private LinearLayout zoomRowView;
    private LinearLayout deckPlate;
    private LinearLayout deckLabels;
    private TextView deckCountLabel;
    private TextView deckShutterLabel;
    private TextView deckFilmLabel;
    private TextView hudMm;
    private TextView hudCount;
    private TextView hudIso;
    private TextView hudSpeed;
    private final java.util.List<TextView> engravedLabels =
            new java.util.ArrayList<>();
    private boolean retroLayout;
    // Adaptive layout tiers, by window size in dp (never by device
    // model): WIDE caps the column width on foldables/tablets,
    // TALL (21:9-class) distributes the extra height into spacing
    // and taller deck/rows instead of one void around the housing,
    // SHORT compresses rows/labels so the deck stays reachable,
    // STANDARD is the original layout byte-for-byte (Xiaomi 15).
    private static final int TIER_STANDARD = 0;
    private static final int TIER_TALL = 1;
    private static final int TIER_SHORT = 2;
    private static final int TIER_WIDE = 3;
    private int layoutTier = TIER_STANDARD;
    private int lastInsetTop;
    private int lastInsetBottom;
    /** Ratio of the main-lens segment (ratio labels are relative to
     *  it); 1 until the zoom table resolves. */
    private float zoomMainRatio = 1f;
    /** Main lens aperture from characteristics, 0 when unknown. */
    private float lensAperture;
    private boolean resumed = false;
    /** Settings-sheet controls, kept so syncSettingsSheet can update
     *  them without rebuilding the sheet. */
    private M3SwitchView gridSwitch;
    private M3SwitchView levelSwitch;
    private M3SwitchView realisticSwitch;
    private M3SwitchView fastCaptureSwitch;
    private M3SwitchView soundSwitch;
    /** Phase 4 (weather-develop): the auto scene film pick switch. */
    private M3SwitchView sceneAutoSwitch;
    /** Phase 5 (defects): the three overlay switches + intensity slider. */
    private M3SwitchView leakSwitch;
    private M3SwitchView scratchSwitch;
    private M3SwitchView dustSwitch;
    private android.widget.SeekBar defectIntensitySeek;
    private TextView defectIntensityLabel;
    private M3SegmentedView meteringSegmented;
    private LinearLayout wbChipRow;
    private LinearLayout shutterChipRow;
    private LinearLayout isoChipRow;
    private LinearLayout maxIsoChipRow;
    private boolean settingsBuilt = false;
    private String chipCapsSignature = "";

    private boolean realisticMode = false;
    private volatile FilmRollStore.FilmRoll currentRoll;
    private volatile File captureTarget;
    private String selectedFilm;
    private String selectedPaper;
    /** Phase 4 (weather-develop): true once the user hand-picks a film,
     *  paper or medium in this camera session, so the auto scene pick
     *  never overwrites a manual choice. Set by the UI taps, not by the
     *  recommendation apply itself (see sceneApplying). */
    private boolean sceneManualOverride = false;
    /** True while applySceneRecommendation is driving selectFilm /
     *  selectPaper, so those calls do not set sceneManualOverride. */
    private boolean sceneApplying = false;

    /** Detail pass: device capability caps, read once per open (see
     *  readCaps). Every control checks its cap before acting, so a
     *  phone that cannot do something never offers it. */
    private Range<Integer> evRange;
    private Rational evStep;
    private boolean hasFlash;
    private int[] awbModes;
    private int[] noiseReductionModes;
    private boolean canMeterRegions;
    private Rect activeArray;
    private boolean manualSensor;
    private Range<Long> exposureRange;
    private Range<Integer> isoRange;
    private float maxZoom = 1f;
    private long minFrameDurationNs = 33_333_333L;
    /** Last metered ISO / exposure from the preview, for the capped
     *  auto exposure (see cappedAutoExposure). Only AE-on frames
     *  update it: a manual (capped) preview frame just echoes the
     *  values the app set, which say nothing about the scene. Written
     *  on the camera handler thread, read when building capture
     *  requests: volatile. */
    private volatile int lastMeteredIso = -1;
    private volatile long lastMeteredExposureNs = -1L;
    /** Whether the repeating preview is currently running the capped
     *  auto exposure (AE off, manual capped values) rather than HAL
     *  AE or the user's own manual exposure. Set when the preview
     *  request is built (see buildPreviewRequest), read on the camera
     *  handler thread by the preview callback to decide whether the
     *  scene needs re-metering. Volatile. */
    private volatile boolean cappedPreviewActive = false;
    /** A re-meter burst is in flight (see remeterExposure). Guard so
     *  the preview callback cannot stack bursts. Volatile: written
     *  and read on the camera handler thread. */
    private volatile boolean remeterInFlight = false;
    /** When the last re-meter ran (ms since epoch). 0 forces one at
     *  the next preview frame (see invalidateMetering). Volatile:
     *  written on the UI thread, read on the camera handler thread. */
    private volatile long lastRemeterAtMs = 0L;
    /** CONTROL_ZOOM_RATIO range (API 30+), null when the device does
     *  not offer it. With it, ratios below 1x actually zoom out: the
     *  HAL switches to the ultra-wide physical lens. Without it only
     *  the crop-region path exists, which cannot go below 1x. */
    private Range<Float> zoomRatioRange;
    /** Tap-to-focus + manual focus: the logical camera's minimum focus
     *  distance in diopters (LENS_INFO_MINIMUM_FOCUS_DISTANCE), -1 when
     *  unknown. > 0 means the lens can focus manually; <= 0 (a
     *  fixed-focus lens) means MF is unavailable. Read in readCaps. */
    private float minFocusDistance = -1f;
    /** The minimum focus distance per zoom ratio, aligned with
     *  zoomRatios: the smallest LENS_INFO_MINIMUM_FOCUS_DISTANCE among
     *  the lenses that can produce that ratio (a fixed-focus lens
     *  reports 0 and disables MF for that ratio rather than promising
     *  what it cannot do). A ratio no lens owns (2x/3x are HAL-zoom
     *  stops) falls back to the main lens's value in
     *  resolveZoomLenses. Null until resolveZoomLenses fills it; the
     *  logical camera's value is the fallback. */
    private float[] zoomMinFocus;
    /** The tap-focus lock: the AF/AE metering rectangles of the last
     *  successful tap, in active-array coordinates, or null when no
     *  lock is held. While set, the still and preview requests keep
     *  AF_MODE_AUTO on these regions instead of continuous AF, so the
     *  shot keeps the tapped focus. Cleared by a new tap, a zoom
     *  change, the MF switch, or the camera closing. */
    private volatile MeteringRectangle[] tapFocusRegions;
    /** The regions of the tap currently in flight (the repeating
     *  request does not carry them yet, so the callback reads this
     *  field instead of the request). */
    private volatile MeteringRectangle[] focusTapRegions;
    /** True while a tap-focus AF trigger is in flight (waiting for
     *  the AF state). The generation guards the timeout: a newer tap
     *  makes an older timeout a no-op. */
    private volatile boolean focusTapInFlight = false;
    private volatile int focusTapGeneration = 0;
    /** When the in-flight trigger was fired (ms): the AF state
     *  observed sooner than ~200 ms later is the stale state of the
     *  previous lock, not this tap's result. */
    private volatile long focusTriggerAtMs = 0;
    /** The AF/MF toggle + the manual-focus row (slider + distance). */
    private TextView focusButton;
    private LinearLayout mfRow;
    private MfSliderView mfSlider;
    private TextView mfDistanceLabel;
    /** The viewfinder tap's down point, for the tap-vs-drag test. */
    private float tapDownX;
    private float tapDownY;
    private long tapDownMs;
    /** Four focal segments, Snapseed style, on the one logical rear
     *  camera. mainId is the CDD primary rear camera (lowest numeric
     *  rear id). The segments are target equivalent focals, not fixed
     *  multiples: [widest, main, 2x main, 3x main], where main is the
     *  logical camera's own equivalent focal (Xiaomi 15: 23.1 mm,
     *  vivo X200 Ultra: 34.9 mm) and widest is the widest equivalent
     *  focal the device reports (Xiaomi 15: 14.3 mm, vivo: 14.0 mm).
     *  zoomRatios are target / ref, where ref is the reference focal
     *  -- the equivalent focal closest to 24 mm, which is the HAL's
     *  zoom-ratio base. On most devices ref IS the main lens, so the
     *  ratios come out [widest, 1, 2, 3] as before; on vivo the
     *  logical camera takes ratio 1.0 as its 14 mm ultra-wide, so ref
     *  is 14.0 and the ratios are [1.0, 2.49, 4.99, 7.48] instead.
     *  zoomLabels are the target focals in millimetres ("14mm",
     *  "23mm", "46mm", "69mm" on a Xiaomi 15; "14mm", "35mm",
     *  "70mm", "105mm" on a vivo X200 Ultra), computed at runtime
     *  from ratio x ref -- never hardcoded. A device with no
     *  ultrawide has [main, 2x main, 3x main]. No camera switching
     *  any more: the zoom is CONTROL_ZOOM_RATIO when the device
     *  offers it, otherwise a SCALER_CROP_REGION on the logical
     *  camera, and the HAL itself decides which physical lens takes
     *  the shot. The ratios come from every rear physical lens, not
     *  just the logical camera's focal list -- several OEMs report a
     *  single focal for the logical camera, which left build #37
     *  with a lone "1×". zoomFactor is the ratio actually applied. */
    private String mainId;
    /** Front camera support: frontId is the lowest numeric
     *  LENS_FACING_FRONT id (resolved in resolveZoomLenses, null when
     *  the device has none). frontFacing is session-only state -- a
     *  cold start always opens the rear camera, and nothing about the
     *  facing is persisted. The rear zoom ratio, flash choice and
     *  focus mode live in CameraSettings and are never overwritten by
     *  the front camera, so flipping back restores them exactly. */
    private String frontId;
    private boolean frontFacing = false;
    /** A facing flip is in flight (device closing/opening, session
     *  configuring). Blocks a second flip until the new session
     *  configures, fails, or the flip timeout clears it -- rapid
     *  flips must not stack two opens on one cameraDevice. */
    private boolean flipInFlight = false;
    private int flipGeneration = 0;
    /** The front camera failed to open once this visit: the flip
     *  button stays visible but dimmed and refuses, instead of
     *  looping a broken front HAL. */
    private boolean frontOpenFailed = false;
    /** Front flash choice when the front camera has no flash unit:
     *  the flash slider then drives the screen fill light. Session-
     *  only and separate from the stored rear flash choice, so the
     *  rear state is restored untouched on flip-back. A front camera
     *  WITH a flash unit uses the stored choice like the rear. */
    private int frontFlashMode = CameraSettings.FLASH_OFF;
    /** True while the screen fill light is up for a still. The capped
     *  auto exposure stands down while it is (see cappedAutoExposure)
     *  so the HAL meters under the fill light. Volatile: set on the
     *  UI thread, read when building requests on the camera thread. */
    private volatile boolean screenFillActive = false;
    /** Window brightness before the fill light raised it, restored
     *  when the fill goes down. */
    private float savedScreenBrightness = -1f;
    private float[] zoomRatios = {1f};
    private String[] zoomLabels = {"1×"};
    private float zoomFactor = 1f;
    /** Phase 6: resolveZoomLenses failed once already -- the retry in
     *  its catch runs a single second attempt, never a loop. */
    private boolean zoomResolveRetried = false;
    /** fix108: declared here (not with the other camera fields below)
     *  because zoomResolveRetryRunnable's initializer reads it -- a
     *  field initializer may not reference a field declared later in
     *  the class (JLS 8.3.3 illegal forward reference; this is what
     *  failed build #110). */
    private boolean permissionGranted = false;
    /** fix108: the camera service briefly reports an empty camera
     *  list right after a HAL crash (the #108 lens-diag shows
     *  cameras=[] for under a second, then cameras=[0,1] again), so
     *  an empty list / throw is not yet "no camera": one delayed
     *  retry runs ~700 ms later. zoomResolveRetryPending is true
     *  while that retry is outstanding, and startCamera refuses to
     *  report "no camera" until it settles. */
    private boolean zoomResolveDelayedRetried = false;
    private boolean zoomResolveRetryPending = false;
    private final Runnable zoomResolveRetryRunnable = () -> {
        zoomResolveRetryPending = false;
        if (isFinishing() || isDestroyed()) return;
        resolveZoomLenses();
        if (mainId != null) {
            // Only open while resumed: opening the camera under a
            // paused page would hold the camera in the background,
            // and onResume's reopen path opens it anyway once the
            // page is back. (mainId is recovered either way.)
            if (resumed && permissionGranted) startCameraWhenReady();
        } else {
            showErrorAndFinish("这台设备没有摄像头。");
        }
    };
    /** Phase 6 lens diagnosis (step 0 -- no switching logic reads
     *  any of this): the 35 mm reference focal the zoom table was
     *  built against (the equiv focal closest to 24 mm), one equiv
     *  focal per rear/physical camera id for the target-lens lookup,
     *  and a flag asking the next preview result for a log line. */
    private float lensDiagRefFocal = 24f;
    private final java.util.LinkedHashMap<String, Float> lensDiagEquivById =
            new java.util.LinkedHashMap<>();
    private boolean lensDiagPendingZoom = true;
    /** Phase 6: serialises lens-diag file writes (main thread for the
     *  header, camera thread for the switch/still lines). */
    private static final Object LENS_DIAG_LOCK = new Object();
    /** Four-segment design: the segment -> lens map is gone -- every
     *  segment is the logical camera with HAL zoom, so both arrays are
     *  always all null. They stay allocated (and stay in the five
     *  parallel arrays) so the clip / reachability / clamp machinery
     *  keeps working unchanged: a null entry simply means "no lens
     *  behind this segment". Never hardcoded ids or ratios. */
    private String[] zoomPhysicalIds;
    private String[] zoomDirectIds;
    /** Phase 6 Scheme A: the characteristics of the lens behind the
     *  current shot -- the directly opened lens's, else the logical
     *  camera's. readCaps' session-level caps (EV, ISO, AWB)
     *  stay the logical camera's; only the per-lens fields (active
     *  array, flash, RAW, AF modes, sensor orientation) follow this. */
    private CameraCharacteristics activeLensChars;
    /** Phase 6 Scheme A, direct-open fallback: the standalone camera
     *  id currently open as the camera (null when the logical camera
     *  is open). */
    private String directCameraId;
    /** Phase 6 Scheme A: direct-open ids that failed once in this
     *  visit -- never retried, so a blocked id cannot loop. */
    private final java.util.HashSet<String> directOpenFailed =
            new java.util.HashSet<>();
    /** Phase 6 Scheme A: a direct open is in flight, and its target
     *  id (cleared by closeCamera, so a stale callback cannot reopen
     *  after the page went away). */
    private boolean directOpenInFlight = false;
    private String directOpenTarget = null;
    /** Phase 6 orientation: the device's real orientation from an
     *  OrientationEventListener, in listener degrees -- 0 natural
     *  portrait, 90 left side at the top, 180 upside down, 270 right
     *  side at the top (see the Android reference: the value grows
     *  counter-clockwise from natural). Volatile: the listener writes
     *  on the main thread, jpegOrientation reads on the camera thread.
     *  The page is portrait-locked, so the display rotation this used
     *  to read was always 0 -- the orientation below is the only
     *  thing that knows the phone is sideways. */
    private OrientationEventListener deviceOrientationListener;
    private volatile int deviceOrientationBucket = 0;
    private boolean orientationBucketInit = false;
    /** Phase 6 orientation: the ExifInterface orientation of the
     *  still in flight, snapshotted in doStillCapture -- writeDng
     *  reads it later, when the phone may already have moved. */
    private int stillDngOrientation = ExifInterface.ORIENTATION_NORMAL;
    /** Phase 6: the viewfinder's output-direction indicator (see
     *  OutputDirectionView), top-centre inside the preview. */
    private OutputDirectionView directionIndicator;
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

    private HandlerThread cameraThread;
    private Handler cameraHandler;
    /** Phase 6: main-thread handler for the zoom throttle (see
     *  scheduleZoomRefresh). The camera handler is a background
     *  thread; a delayed preview refresh belongs on the main thread. */
    private final android.os.Handler mainHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    /** Phase 6: a zoom refresh is already queued (see setZoomRatio). */
    private boolean zoomRefreshPending = false;
    /** When the last zoom preview refresh was issued (main thread);
     *  scheduleZoomRefresh is leading-edge, so a lone tap refreshes
     *  at once and only a burst of taps coalesces. */
    private long lastZoomRefreshAtMs = 0L;
    /** When the last segment switch happened; the capped preview's
     *  re-meter burst waits until the lens transition settles
     *  instead of flashing AE-on frames mid-switch. Volatile: read
     *  on the camera thread. */
    private volatile long lastZoomSwitchAtMs = 0L;
    /** Engine the cached filmInfos list was built for (-1 = none);
     *  syncAllControls runs on every segment tap and must not
     *  rebuild the film catalog each time. */
    private int filmInfosEngine = -1;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    /** fix108: session generation. createSession is asynchronous --
     *  onConfigured lands ~500 ms later, and a second createSession
     *  in that window (another segment tap, a fallback rebuild, a
     *  restore, a reopen) used to swap the previewSurface field under
     *  the first session's onConfigured, which then built its preview
     *  request with a Surface its session never saw and died with
     *  IllegalArgumentException (unconfigured Surface) in
     *  startPreview -- build #108's segment-switch crash. Every
     *  createSession now bumps this generation and captures its own
     *  Surface; a callback only honours its own generation. Bumped
     *  in closeCamera too, so a stale callback can never outlive the
     *  open it belonged to. */
    private volatile int sessionGeneration = 0;
    /** Phase 6 (v1 audit S-03): the device-open generation, one per
     *  startCamera open -- the session generation above cannot serve
     *  here, because createSession bumps it for every session build
     *  and would invalidate a still-current device's callbacks.
     *  Bumped in startCamera (when the open is issued) and in
     *  closeCamera (when the device is dropped); the device callback
     *  is built per open by newDeviceCallback and only honours its
     *  own generation, the same pattern as the direct-open callback
     *  (newDirectDeviceCallback) and the session callback
     *  (newSessionStateCallback). */
    private volatile int deviceGeneration = 0;
    /** fix108: true from createSession until that session's
     *  onConfigured / onConfigureFailed settles. A segment tap in
     *  this window queues its target (pendingZoomRatio) instead of
     *  starting a second rebuild. */
    private volatile boolean sessionConfiguring = false;
    /** fix108: the segment ratio tapped while a session was still
     *  configuring (Float.NaN = none). Applied once the current
     *  session settles; a direct tap supersedes it. */
    private float pendingZoomRatio = Float.NaN;
    /** fix108: a preview-start retry was already spent for this
     *  failure chain (see startPreview). Cleared on a successful
     *  preview start and on closeCamera, so a broken session is
     *  rebuilt at most once instead of looping. */
    private volatile boolean previewStartRetryUsed = false;
    private ImageReader captureReader;
    /** A second still reader (JPEG) for zoomed shots: a zoomed RAW
     *  still is rejected by the HAL (build #51: "拍摄失败 (0)"), so
     *  zoomed shots go out as JPEG -- which is also how the HAL
     *  switches to the ultra-wide/tele lens for the zoomed field of
     *  view. Null when the device has no RAW support, in which case
     *  captureReader is already JPEG. */
    private ImageReader jpegReader;
    /** True when this shot's still is a DNG: only at 1x with RAW
     *  support. Set per shot in takePicture, read in doStillCapture. */
    private boolean captureStillRaw = true;
    /** Phase 6: the still already retried once at a fallback size
     *  (see doStillCapture) -- a second refusal is reported, never
     *  retried again. Reset per shot in takePicture. */
    private boolean stillRetried = false;
    /** Multi-resolution RAW reader (API 31+): on a logical
     *  multi-camera a plain RAW stream pins the HAL to the default
     *  physical lens, so zoomed RAW either fails or never switches
     *  lenses. The multi-resolution reader is the platform route
     *  for RAW from whichever physical lens is active. Null when
     *  the device does not advertise it -- captureReader then
     *  carries RAW the legacy way and a zoomed RAW still is
     *  attempted anyway (identical-sensor logical cameras may
     *  switch), with a same-session JPEG fallback. */
    private MultiResolutionImageReader multiRawReader;
    /** The multi-resolution session failed to configure once this
     *  visit: rebuild legacy readers instead of looping. */
    private boolean multiRawDisabled = false;
    /** Zoom ratios whose RAW still failed this visit (HAL refusal
     *  or watchdog timeout): those segments shoot JPEG directly
     *  instead of paying a failed RAW attempt every frame. Keyed
     *  by rounded ratio; cleared when the camera closes. */
    private final java.util.HashSet<String> rawFailedRatios =
            new java.util.HashSet<>();
    /** This shot already fell back from RAW to JPEG once. */
    private boolean rawFellBack = false;
    /** Shot generation for the RAW watchdog; bumped per shot. */
    private volatile int shotGeneration = 0;
    /** The still image has landed (onCaptured ran): the RAW
     *  watchdog must not fire into the render that follows. */
    private volatile boolean stillLanded = false;
    /** Zoom ratio snapshotted for this shot (DNG crop framing). */
    private float stillZoomRatio = 1f;
    /** Physical lens id the RAW image came from, when the
     *  multi-resolution reader can name it. */
    private volatile String stillRawPhysicalId = null;
    /** Phase 6: the preview-size JPEG reader of a fallback session
     *  (see rebuildSessionForFallbackStill). Null on the normal
     *  session; stillReader() returns this while it is set. */
    private ImageReader fallbackStillReader = null;
    /** Phase 6: the fallback still shoots at 1x with no zoom control
     *  -- the size and the lens switch are both suspects, so both go. */
    private boolean fallbackStillNoZoom = false;
    /** The shutter-speed button next to the zoom strip: it cycles the
     *  prototype's speeds (AUTO, 1/2000, 1/500, 1/125, 1/30, 1/8) on
     *  tap. */
    private TextView shutterSpeedButton;
    /** The shutter-sound timbre segmented control in the settings
     *  sheet. */
    private M3SegmentedView timbreSegmented;
    /** The mechanical shutter sounds (SoundPool, media stream): the
     *  three CC0 files, loaded by name -- this build does not generate
     *  R.java, so there is no R.raw to reference. A missing file (id
     *  0) falls back to the synthesized click. */
    private android.media.SoundPool soundPool;
    private int[] shutterSoundIds;
    private CameraCharacteristics characteristics;
    private boolean captureRaw = false;
    private Size previewSize;
    private int sensorOrientation = 0;

    /** The still's result, for DngCreator; the image that arrived first. */
    private TotalCaptureResult pendingResult;
    private Image pendingRawImage;

    private volatile boolean rendering = false;

    /** True while a hardware half-press (KEYCODE_FOCUS, e.g. the
     *  Xperia shutter button's first stage) has engaged centre AF
     *  and the button has not been released yet. Only a release
     *  that matches an engaged half-press unlocks focus, so letting
     *  go after a press that was ignored (sheet open, MF) never
     *  clears a tap-focus lock the user set by touch. Main thread
     *  only (key events). */
    private boolean halfPressFocusActive = false;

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
        // Phase 4: the tactile theme loads in buildUi, so every view is
        // born in the right skin.
        buildUi();
        initSoundPool();
        // Phase 3: the level indicator's sensor, if the device has one.
        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager != null) {
            accelerometer = sensorManager.getDefaultSensor(
                    Sensor.TYPE_ACCELEROMETER);
        }
        // Phase 6 orientation: the device's real orientation, for the
        // capture orientation and the viewfinder direction indicator.
        // SENSOR_DELAY_UI is fast enough for a four-bucket indicator
        // and cheap enough to leave running while the page is resumed.
        deviceOrientationListener = new OrientationEventListener(
                this, SensorManager.SENSOR_DELAY_UI) {
            @Override
            public void onOrientationChanged(int orientation) {
                CameraActivity.this.onDeviceOrientationChanged(orientation);
            }
        };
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
        selectedPaper = paperForFilm(selectedFilm);
        // Phase 4 (weather-develop): the shooting roll, so a scene pick
        // on open moves the roll's film too (selectFilm only writes the
        // roll when currentRoll is loaded; refreshRollUi loads it later,
        // in onResume, which would be too late for the auto-apply below).
        if (realisticMode) {
            try {
                currentRoll = FilmRollStore.getActiveRoll(this);
            } catch (Throwable ignored) {
                currentRoll = null;
            }
        }
        // Phase 4 (weather-develop): refresh the cached weather in the
        // background (never on the UI thread, never blocking the camera),
        // and apply the scene recommendation once when the auto switch is
        // on. A hand pick later in this session overrides it (see
        // sceneManualOverride); the camera never asks for location.
        WeatherSnapshot.fetchAsync(this, snapshot -> {
        });
        if (CameraSettings.isSceneAuto(this)) {
            applySceneRecommendation(WeatherSnapshot.cachedOrFallback(this), false);
        }
        // Detail pass: resolve the three lenses and read the chosen
        // camera's caps before anything opens, so the control buttons are
        // correct from the first frame.
        resolveZoomLenses();
        syncAllControls();
        if (checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            permissionGranted = true;
            startCameraWhenReady();
        } else {
            // Phase 6 (D3): first ask goes straight to the system
            // dialog; after a refusal the user gets the explanation
            // sheet first, and on permanent denial only the settings
            // entry. The request code is unchanged, so the existing
            // onRequestPermissionsResult still fires.
            PermissionRationale.requestPermission(this, null,
                    Manifest.permission.CAMERA, REQUEST_CAMERA_PERMISSION,
                    "需要相机权限",
                    "没有相机权限就没法取景和拍摄。去设置里打开相机权限后，重新进入相机页即可拍摄。");
        }
        syncPermissionPanel();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        // Phase 6 (D3): the user may have granted the camera permission
        // in Settings and come back -- re-check before deciding whether
        // the camera can open.
        if (!permissionGranted
                && checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            permissionGranted = true;
        }
        syncPermissionPanel();
        // Phase 6: do not re-open while an open is already in flight --
        // the permission result and onResume can both fire for one
        // resume, and the second startCamera used to race the first
        // open callback.
        if (permissionGranted && !rendering && cameraDevice == null && !cameraOpening) {
            startCameraWhenReady();
        }
        syncAllControls();
        updateOrientationListener();
        refreshRollUi();
    }

    @Override
    protected void onPause() {
        resumed = false;
        updateLevelSensor();
        updateOrientationListener();
        closeCamera();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        // fix108: a delayed lens re-enumeration must not land on a
        // dead page (its runnable calls resolveZoomLenses and may
        // show an error on a finished activity).
        mainHandler.removeCallbacks(zoomResolveRetryRunnable);
        if (deviceOrientationListener != null) {
            try {
                deviceOrientationListener.disable();
            } catch (Throwable ignored) {
            }
        }
        if (soundPool != null) {
            try {
                soundPool.release();
            } catch (Throwable ignored) {
            }
            soundPool = null;
        }
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        if (requestCode != REQUEST_CAMERA_PERMISSION) return;
        if (grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            permissionGranted = true;
            syncPermissionPanel();
            startCameraWhenReady();
        } else {
            // S-27: do not finish the page -- stay and show the
            // in-page retry panel (settings + re-request), so a
            // permanent denial is recoverable without leaving.
            permissionGranted = false;
            syncPermissionPanel();
            syncAllControls();
        }
    }

    // ------------------------------------------------------------------ UI

    // ------------------------------------------------------------------ UI

    /** Phase 4: the tactile camera page -- top bar, viewfinder, EV dial,
     *  zoom + shutter-speed row, three-segment bottom deck. All sizes
     *  follow the user's HTML prototype (UIdesign_4_d2ki.html) at the
     *  ~390dp portrait baseline: 14dp side margins, 36dp top bar, 22dp
     *  viewfinder radius, 38dp EV row, 30dp zoom row, 68dp deck. */
    private void buildUi() {
        theme = TactileTheme.load(this);
        final FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(theme.surface);
        rootView = root;

        final LinearLayout mainCol = new LinearLayout(this);
        mainColView = mainCol;
        mainCol.setOrientation(LinearLayout.VERTICAL);
        mainCol.setPadding(dp(14), 0, dp(14), dp(18));
        root.addView(mainCol, new FrameLayout.LayoutParams(-1, -1));

        // Screen fill light (front flash without a flash unit): a
        // full-screen white sheet above the page, alpha 0 until a
        // front still raises it. Not clickable, so touches still
        // reach the page (the capture guards refuse them anyway).
        screenFillView = new View(this);
        screenFillView.setBackgroundColor(0xFFFFFFFF);
        screenFillView.setAlpha(0f);
        screenFillView.setClickable(false);
        screenFillView.setFocusable(false);
        root.addView(screenFillView, new FrameLayout.LayoutParams(-1, -1));

        // Edge-to-edge (targetSdk 36): the window draws behind the
        // status/navigation bars, so the column pads itself by the
        // system-bar insets. This is the build #36 fix, kept: without
        // it the top bar lands on the status icons and cannot be tapped.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            final int top = insets.getSystemWindowInsetTop();
            final int bottom = insets.getSystemWindowInsetBottom();
            lastInsetTop = top;
            lastInsetBottom = bottom;
            applyMainColPadding();
            return insets;
        });
        // Adaptive tiers follow the actual window size, so rotation,
        // split-screen and fold/unfold re-tier without recreation
        // (configChanges already keeps the activity alive).
        root.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, orr, ob) -> {
                    if (r - l != orr - ol || b - t != ob - ot) {
                        updateLayoutTier(r - l, b - t);
                    }
                });

        // --- retro wordmark bar (Console 2001 / Cream Console only;
        // GONE on every other skin, so their layout is untouched) ---
        wordmarkBar = new LinearLayout(this);
        wordmarkBar.setOrientation(LinearLayout.HORIZONTAL);
        wordmarkBar.setGravity(Gravity.CENTER_VERTICAL);
        wordmarkBar.setPadding(dp(12), 0, dp(12), 0);
        wordmarkBar.setVisibility(View.GONE);
        wordmarkText = new TextView(this);
        wordmarkText.setTextSize(17);
        wordmarkText.setTypeface(android.graphics.Typeface.create(
                "sans-serif-black", android.graphics.Typeface.BOLD));
        wordmarkText.setLetterSpacing(0.04f);
        wordmarkBar.addView(wordmarkText,
                new LinearLayout.LayoutParams(-2, -2));
        final View wmSpacer = new View(this);
        wordmarkBar.addView(wmSpacer,
                new LinearLayout.LayoutParams(0, 1, 1f));
        wordmarkTag = new TextView(this);
        wordmarkTag.setTextSize(9.5f);
        wordmarkTag.setGravity(Gravity.RIGHT);
        wordmarkTag.setLetterSpacing(0.22f);
        wordmarkTag.setLineSpacing(0f, 1.5f);
        wordmarkBar.addView(wordmarkTag,
                new LinearLayout.LayoutParams(-2, -2));
        wordmarkLed = new View(this);
        final LinearLayout.LayoutParams ledLp =
                new LinearLayout.LayoutParams(dp(8), dp(8));
        ledLp.leftMargin = dp(10);
        wordmarkBar.addView(wordmarkLed, ledLp);
        mainCol.addView(wordmarkBar,
                new LinearLayout.LayoutParams(-1, dp(48)));

        // --- top bar: flash slider | engine switch | gear button ---
        // Wrapped in the controls plate: plain (no bg/padding) on
        // other skins, a beveled inner plate + engraved labels on
        // the retro presets.
        controlsPlate = new LinearLayout(this);
        controlsPlate.setOrientation(LinearLayout.VERTICAL);
        controlsPlate.setClipChildren(false);
        final LinearLayout.LayoutParams controlsPlateLp =
                new LinearLayout.LayoutParams(-1, -2);
        controlsPlateLp.bottomMargin = dp(10);
        mainCol.addView(controlsPlate, controlsPlateLp);
        final LinearLayout topBar = new LinearLayout(this);
        topBarView = topBar;
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        // Do not clip children: the gear button sinks 2.5dp on press
        // and is exactly as tall as the bar, so the bar's default
        // clip would cut its bottom edge off while pressed.
        topBar.setClipChildren(false);
        final LinearLayout.LayoutParams topLp =
                new LinearLayout.LayoutParams(-1, dp(36));
        controlsPlate.addView(topBar, topLp);
        controlsLabels = new LinearLayout(this);
        controlsLabels.setOrientation(LinearLayout.HORIZONTAL);
        controlsLabels.setVisibility(View.GONE);
        final LinearLayout.LayoutParams ctlLabelLp =
                new LinearLayout.LayoutParams(-1, -2);
        ctlLabelLp.topMargin = dp(4);
        controlsPlate.addView(controlsLabels, ctlLabelLp);
        controlsLabels.addView(engravedLabel("闪光灯"),
                new LinearLayout.LayoutParams(dp(58), -2));
        final LinearLayout.LayoutParams engLabelLp =
                new LinearLayout.LayoutParams(0, -2, 1f);
        engLabelLp.leftMargin = dp(8);
        engLabelLp.rightMargin = dp(8);
        controlsLabels.addView(engravedLabel("渲染引擎"), engLabelLp);
        controlsLabels.addView(engravedLabel("设置"),
                new LinearLayout.LayoutParams(dp(44), -2));

        // Phase 6 (D3): low-storage strip -- hidden unless free space
        // drops below the banner threshold; refreshRollUi() keeps it
        // current. Tactile error colours so it reads on any skin.
        storageBanner = new TextView(this);
        storageBanner.setTextSize(13);
        storageBanner.setTextColor(theme.onErrorContainer);
        final GradientDrawable bannerBg = new GradientDrawable();
        bannerBg.setColor(theme.errorContainer);
        bannerBg.setCornerRadius(dp(12));
        storageBanner.setBackground(bannerBg);
        storageBanner.setPadding(dp(14), dp(9), dp(14), dp(9));
        storageBanner.setVisibility(View.GONE);
        final LinearLayout.LayoutParams bannerLp =
                new LinearLayout.LayoutParams(-1, -2);
        bannerLp.bottomMargin = dp(10);
        mainCol.addView(storageBanner, bannerLp);

        flashSlider = new TactileFlashSliderView(this);
        flashSlider.setTheme(theme);
        flashSlider.setState(CameraSettings.getFlash(this));
        flashSlider.setOnFlashChangeListener(mode -> setFlash(mode));
        topBar.addView(flashSlider,
                new LinearLayout.LayoutParams(dp(78), dp(36)));

        engineSwitch = new TactileEngineSwitchView(this);
        engineSwitch.setTheme(theme);
        engineSwitch.setOnEngineChangeListener(mode -> setEngine(mode));
        final LinearLayout.LayoutParams engLp =
                new LinearLayout.LayoutParams(0, dp(36), 1f);
        engLp.leftMargin = dp(8);
        engLp.rightMargin = dp(8);
        topBar.addView(engineSwitch, engLp);

        settingsButton = new TactileGearButton(this);
        settingsButton.setTheme(theme);
        settingsButton.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            showSettingsSheet();
        });
        topBar.addView(settingsButton,
                new LinearLayout.LayoutParams(dp(36), dp(36)));

        // --- viewfinder: flexible container + housing sized to the
        // preview's displayed aspect (layoutHousing), centred ---
        housingContainer = new FrameLayout(this);
        mainCol.addView(housingContainer,
                new LinearLayout.LayoutParams(-1, 0, 1f));
        finderHousing = new FrameLayout(this);
        final GradientDrawable housingBg = new GradientDrawable();
        housingBg.setColor(theme.surfaceContainer);
        housingBg.setCornerRadius(dp(22));
        finderHousing.setBackground(housingBg);
        finderHousing.setPadding(dp(5), dp(5), dp(5), dp(5));
        final float housingW0 =
                getResources().getDisplayMetrics().widthPixels - dp(32);
        final int initHousingH =
                (int) ((housingW0 - dp(10)) * 4f / 3f + dp(10));
        housingContainer.addView(finderHousing,
                new FrameLayout.LayoutParams(-1, initHousingH, Gravity.CENTER));

        // Screen: black, 16dp rounded corners, clips the preview.
        final FrameLayout screen = new FrameLayout(this);
        final GradientDrawable screenBg = new GradientDrawable();
        screenBg.setColor(0xFF000000);
        screenBg.setCornerRadius(dp(16));
        screen.setBackground(screenBg);
        screen.setClipToOutline(true);
        screen.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(),
                        view.getHeight(), dp(16));
            }
        });
        finderHousing.addView(screen, new FrameLayout.LayoutParams(-1, -1));

        previewView = new AutoFitTextureView(this);
        previewView.setSurfaceTextureListener(textureListener);
        previewView.setAspectRatio(3, 4);
        screen.addView(previewView, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        overlayView = new CameraOverlayView(this);
        overlayView.setTheme(theme);
        // Phase 6 level feedback: one buzz on entering level (the
        // overlay reports each entry once; see CameraOverlayView).
        overlayView.setOnLevelOkListener(ok -> {
            if (ok) buzz(15);
        });
        screen.addView(overlayView, new FrameLayout.LayoutParams(-1, -1));

        // One compact badge (top-left): engine + film, 10sp, dark
        // translucent pill, per the prototype. No "取景中" text anywhere
        // on this page.
        vfBadge = pillText("SPEKTRALAB",
                0x9418181C, 0xFFF4F4F6);
        vfBadge.setLetterSpacing(0.06f);
        final FrameLayout.LayoutParams badgeLp =
                new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT);
        badgeLp.leftMargin = dp(12);
        badgeLp.topMargin = dp(12);
        screen.addView(vfBadge, badgeLp);

        // Phase 6: the output-direction indicator: a triangle
        // pointing at the finished photo's "up" + the "照片输出方向"
        // label. Driven by the same OrientationEventListener bucket
        // as the capture orientation, so it can never disagree with
        // the finished photo. fix108: its anchor moves with the
        // bucket (see updateDirectionIndicator) -- the initial
        // position here is upright portrait, pushed below the film
        // badge row (the badge fills the top row at top-left).
        directionIndicator = new OutputDirectionView(this);
        final FrameLayout.LayoutParams dirLp =
                new FrameLayout.LayoutParams(-2, -2,
                        Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        dirLp.topMargin = dp(56);
        screen.addView(directionIndicator, dirLp);

        // Transient capture states ("拍摄中…", "渲染中…", failures) as
        // a pill overlaid at the bottom of the viewfinder; hidden while
        // idle (refreshRollUi hides it when not rendering).
        statusPill = pillText("", 0x9418181C, 0xFFF4F4F6);
        statusPill.setTextSize(11);
        statusPill.setVisibility(View.GONE);
        final FrameLayout.LayoutParams statusLp =
                new FrameLayout.LayoutParams(-2, -2,
                        Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        statusLp.bottomMargin = dp(12);
        screen.addView(statusPill, statusLp);

        // Flash feedback: a full-screen white flash on capture.
        flashView = new View(this);
        flashView.setBackgroundColor(0xFFFFFFFF);
        flashView.setAlpha(0f);
        screen.addView(flashView, new FrameLayout.LayoutParams(-1, -1));

        // Retro HUD corners (wayfinding mono, real state; GONE on
        // other skins): mm / count / ISO / speed+aperture.
        hudMm = hudText();
        final FrameLayout.LayoutParams hudMmLp =
                new FrameLayout.LayoutParams(-2, -2,
                        Gravity.TOP | Gravity.LEFT);
        hudMmLp.leftMargin = dp(11);
        hudMmLp.topMargin = dp(8);
        screen.addView(hudMm, hudMmLp);
        hudCount = hudText();
        final FrameLayout.LayoutParams hudCountLp =
                new FrameLayout.LayoutParams(-2, -2,
                        Gravity.TOP | Gravity.RIGHT);
        hudCountLp.rightMargin = dp(11);
        hudCountLp.topMargin = dp(8);
        screen.addView(hudCount, hudCountLp);
        hudIso = hudText();
        final FrameLayout.LayoutParams hudIsoLp =
                new FrameLayout.LayoutParams(-2, -2,
                        Gravity.BOTTOM | Gravity.LEFT);
        hudIsoLp.leftMargin = dp(11);
        hudIsoLp.bottomMargin = dp(8);
        screen.addView(hudIso, hudIsoLp);
        hudSpeed = hudText();
        final FrameLayout.LayoutParams hudSpeedLp =
                new FrameLayout.LayoutParams(-2, -2,
                        Gravity.BOTTOM | Gravity.RIGHT);
        hudSpeedLp.rightMargin = dp(11);
        hudSpeedLp.bottomMargin = dp(8);
        screen.addView(hudSpeed, hudSpeedLp);

        // Tap-to-focus: the screen (which fills the housing exactly)
        // claims taps; the overlay and the preview underneath never
        // consume touches, so every tap in the viewfinder arrives here.
        screen.setOnTouchListener((v, e) -> onViewfinderTouch(e));

        finderHousing.post(() -> layoutHousing());
        housingContainer.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, orr, ob) -> {
                    if (r - l != orr - ol || b - t != ob - ot) {
                        layoutHousing();
                    }
                });

        // --- EV row: stylized EV badge + tick dial (prototype).
        // Retro presets: plate with -/+ step buttons, engraved
        // scale, knurled wheel and LED readout (same EvDialView). ---
        evPlate = new LinearLayout(this);
        evPlate.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout evRow = new LinearLayout(this);
        evRowView = evRow;
        evRow.setOrientation(LinearLayout.HORIZONTAL);
        evRow.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout.LayoutParams evRowLp =
                new LinearLayout.LayoutParams(-1, dp(38));
        final LinearLayout evBadge = new LinearLayout(this);
        evBadgeView = evBadge;
        evBadge.setOrientation(LinearLayout.HORIZONTAL);
        evBadge.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout.LayoutParams evBadgeLp =
                new LinearLayout.LayoutParams(dp(78), -2);
        final TextView evLabel = new TextView(this);
        evLabelView = evLabel;
        evLabel.setText("EV");
        evLabel.setTextSize(19);
        evLabel.setTypeface(android.graphics.Typeface.create(
                android.graphics.Typeface.SERIF,
                android.graphics.Typeface.BOLD_ITALIC));
        evLabel.setTextColor(theme.onSurface);
        evBadge.addView(evLabel);
        evReadout = new TextView(this);
        evReadout.setText(formatEvValue(CameraSettings.getEv(this)));
        evReadout.setTextSize(12);
        evReadout.setTypeface(null, android.graphics.Typeface.BOLD);
        evReadout.setTextColor(theme.onSurfaceVariant);
        evReadout.setFontFeatureSettings("tnum");
        final LinearLayout.LayoutParams evReadoutLp =
                new LinearLayout.LayoutParams(-2, -2);
        evReadoutLp.leftMargin = dp(4);
        evBadge.addView(evReadout, evReadoutLp);
        evRow.addView(evBadge, evBadgeLp);
        evMinusButton = retroStepButton("−", -1);
        evRow.addView(evMinusButton,
                new LinearLayout.LayoutParams(dp(38), dp(40)));
        evMainCol = new LinearLayout(this);
        evMainCol.setOrientation(LinearLayout.VERTICAL);
        evScaleRow = new LinearLayout(this);
        evScaleRow.setOrientation(LinearLayout.HORIZONTAL);
        evScaleRow.setVisibility(View.GONE);
        for (String tick : new String[]{"−2", "−1", "EV", "+1", "+2"}) {
            final TextView t = engravedLabel(tick);
            t.setTextSize(9.5f);
            evScaleRow.addView(t,
                    new LinearLayout.LayoutParams(0, -2, 1f));
        }
        final LinearLayout.LayoutParams scaleLp =
                new LinearLayout.LayoutParams(-1, -2);
        scaleLp.bottomMargin = dp(3);
        evMainCol.addView(evScaleRow, scaleLp);
        evDial = new EvDialView(this);
        evDial.setTheme(theme);
        evDial.setSteps(CameraSettings.EV_STEPS);
        evDial.setOnValueChangeListener((i, v) -> setEv(v));
        final LinearLayout.LayoutParams evDialLp =
                new LinearLayout.LayoutParams(-1, dp(36));
        evMainCol.addView(evDial, evDialLp);
        final LinearLayout.LayoutParams evMainLp =
                new LinearLayout.LayoutParams(0, -2, 1f);
        evMainLp.leftMargin = dp(10);
        evRow.addView(evMainCol, evMainLp);
        evPlusButton = retroStepButton("+", 1);
        final LinearLayout.LayoutParams evPlusLp =
                new LinearLayout.LayoutParams(dp(38), dp(40));
        evPlusLp.leftMargin = dp(8);
        evRow.addView(evPlusButton, evPlusLp);
        evPlate.addView(evRow, evRowLp);
        final LinearLayout.LayoutParams evPlateLp =
                new LinearLayout.LayoutParams(-1, -2);
        evPlateLp.topMargin = dp(10);
        mainCol.addView(evPlate, evPlateLp);

        // --- zoom row: 30dp segmented ratios + shutter-speed button
        // (prototype: the strip takes the free width, the button sits
        // on the same row at the same 30dp height; tapping it cycles
        // the speeds instead of opening a second-level strip). ---
        focalPlate = new LinearLayout(this);
        focalPlate.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout zoomRow = new LinearLayout(this);
        zoomRowView = zoomRow;
        zoomRow.setOrientation(LinearLayout.HORIZONTAL);
        zoomRow.setGravity(Gravity.CENTER_VERTICAL);
        zoomSwitch = new M3SegmentedView(this);
        zoomSwitch.setTheme(theme);
        zoomSwitch.setTextSizeSp(11);
        zoomSwitch.setLabels(zoomLabels);
        zoomSwitch.setOnSelectedListener(i -> setZoomRatio(zoomRatios[i]));
        zoomSwitch.setOnDisabledSelectedListener(this::onDisabledZoomSegment);
        syncZoomDisabledSegments();
        zoomRow.addView(zoomSwitch,
                new LinearLayout.LayoutParams(0, dp(30), 1f));
        shutterSpeedButton = new TextView(this);
        shutterSpeedButton.setText(shutterSpeedText());
        shutterSpeedButton.setTextSize(11);
        shutterSpeedButton.setTypeface(null, android.graphics.Typeface.BOLD);
        shutterSpeedButton.setGravity(Gravity.CENTER);
        shutterSpeedButton.setPadding(dp(2), 0, dp(2), 0);
        shutterSpeedButton.setSingleLine(true);
        shutterSpeedButton.setFontFeatureSettings("tnum");
        shutterSpeedButton.setTextColor(theme.onSurface);
        final GradientDrawable speedBg = new GradientDrawable();
        speedBg.setColor(theme.surfaceContainer);
        speedBg.setCornerRadius(dp(10));
        shutterSpeedButton.setBackground(speedBg);
        shutterSpeedButton.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            cycleShutterSpeed();
        });
        // Squeezed from wrap-content (~64dp) to 50dp: the freed
        // width is the flip button's slot beside it, so the focal
        // segments are not the ones paying for it.
        final LinearLayout.LayoutParams speedLp =
                new LinearLayout.LayoutParams(dp(50), dp(30));
        speedLp.leftMargin = dp(6);
        zoomRow.addView(shutterSpeedButton, speedLp);
        // Front/rear flip: beside the shutter-speed rectangle in
        // the focal row. GONE until a front camera is resolved
        // (syncAllControls shows it and squeezes the speed button;
        // with no front camera the speed button takes its full
        // width back).
        flipButton = new TextView(this);
        flipButton.setText("\u21c4");
        flipButton.setTextSize(14);
        flipButton.setTypeface(null, android.graphics.Typeface.BOLD);
        flipButton.setGravity(Gravity.CENTER);
        flipButton.setContentDescription("前置/后置切换");
        flipButton.setTextColor(theme.onSurface);
        final GradientDrawable flipBg = new GradientDrawable();
        flipBg.setColor(theme.surfaceContainer);
        flipBg.setCornerRadius(dp(10));
        flipButton.setBackground(flipBg);
        flipButton.setVisibility(View.GONE);
        flipButton.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            toggleFacing();
        });
        final LinearLayout.LayoutParams flipLp =
                new LinearLayout.LayoutParams(dp(32), dp(30));
        flipLp.leftMargin = dp(6);
        zoomRow.addView(flipButton, flipLp);
        // AF/MF toggle: the same 30dp tonal button as the shutter-speed
        // button, at the row's right end. Hidden when the current lens
        // cannot focus manually (see syncFocusControls).
        focusButton = new TextView(this);
        focusButton.setText("AF");
        focusButton.setTextSize(11);
        focusButton.setTypeface(null, android.graphics.Typeface.BOLD);
        focusButton.setGravity(Gravity.CENTER);
        focusButton.setPadding(dp(8), 0, dp(8), 0);
        focusButton.setTextColor(theme.onSurface);
        final GradientDrawable focusBg = new GradientDrawable();
        focusBg.setColor(theme.surfaceContainer);
        focusBg.setCornerRadius(dp(10));
        focusButton.setBackground(focusBg);
        focusButton.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            toggleFocusMode();
        });
        final LinearLayout.LayoutParams focusLp =
                new LinearLayout.LayoutParams(-2, dp(30));
        focusLp.leftMargin = dp(6);
        zoomRow.addView(focusButton, focusLp);
        final LinearLayout.LayoutParams zoomRowLp =
                new LinearLayout.LayoutParams(-1, dp(30));
        focalPlate.addView(zoomRow, zoomRowLp);
        final LinearLayout.LayoutParams focalPlateLp =
                new LinearLayout.LayoutParams(-1, -2);
        focalPlateLp.topMargin = dp(8);
        mainCol.addView(focalPlate, focalPlateLp);

        // --- manual-focus row: tick slider + distance, only in MF ---
        mfRow = new LinearLayout(this);
        mfRow.setOrientation(LinearLayout.HORIZONTAL);
        mfRow.setGravity(Gravity.CENTER_VERTICAL);
        mfSlider = new MfSliderView(this);
        mfSlider.setTheme(theme);
        mfSlider.setOnValueChangeListener((i, d) -> setFocusDiopters(d));
        mfRow.addView(mfSlider, new LinearLayout.LayoutParams(0, dp(36), 1f));
        mfDistanceLabel = new TextView(this);
        mfDistanceLabel.setText(CameraSettings.focusDistanceLabel(
                CameraSettings.getFocusDiopters(this)));
        mfDistanceLabel.setTextSize(12);
        mfDistanceLabel.setTypeface(null, android.graphics.Typeface.BOLD);
        mfDistanceLabel.setTextColor(theme.onSurfaceVariant);
        mfDistanceLabel.setFontFeatureSettings("tnum");
        final LinearLayout.LayoutParams mfLabelLp =
                new LinearLayout.LayoutParams(-2, -2);
        mfLabelLp.leftMargin = dp(10);
        mfRow.addView(mfDistanceLabel, mfLabelLp);
        mfRow.setVisibility(View.GONE);
        final LinearLayout.LayoutParams mfRowLp =
                new LinearLayout.LayoutParams(-1, dp(36));
        mfRowLp.topMargin = dp(8);
        mainCol.addView(mfRow, mfRowLp);

        // --- bottom deck: preview window | shutter | film window ---
        deckPlate = new LinearLayout(this);
        deckPlate.setOrientation(LinearLayout.VERTICAL);
        deckPlate.setClipChildren(false);
        deckView = new LinearLayout(this);
        deckView.setOrientation(LinearLayout.HORIZONTAL);
        deckView.setGravity(Gravity.CENTER_VERTICAL);
        // Do not clip children: the shutter is 64dp in a 68dp deck
        // and sinks 2.5dp on press, so the deck's default clip
        // would shave its bottom edge off while pressed.
        deckView.setClipChildren(false);
        previewWindow = new TactilePreviewView(this);
        previewWindow.setTheme(theme);
        previewWindow.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            onRollStatusClicked();
        });
        deckView.addView(previewWindow,
                new LinearLayout.LayoutParams(dp(62), dp(62)));
        shutterView = new TactileShutterView(this);
        shutterView.setTheme(theme);
        shutterView.setOnShutterListener(this::takePicture);
        final LinearLayout.LayoutParams shutterLp =
                new LinearLayout.LayoutParams(0, dp(64), 1f);
        shutterLp.gravity = Gravity.CENTER;
        shutterLp.leftMargin = dp(10);
        shutterLp.rightMargin = dp(10);
        deckView.addView(shutterView, shutterLp);
        filmWindow = new TactileFilmWindowView(this);
        filmWindow.setTheme(theme);
        filmWindow.setOnFilmWindowListener(
                new TactileFilmWindowView.OnFilmWindowListener() {
                    @Override
                    public void onSwipeFilm(int direction) {
                        stepFilm(direction);
                    }

                    @Override
                    public void onTapFilm() {
                        showFilmSheet();
                    }
                });
        deckView.addView(filmWindow,
                new LinearLayout.LayoutParams(dp(86), dp(62)));
        final LinearLayout.LayoutParams deckLp =
                new LinearLayout.LayoutParams(-1, dp(68));
        deckPlate.addView(deckView, deckLp);
        deckLabels = new LinearLayout(this);
        deckLabels.setOrientation(LinearLayout.HORIZONTAL);
        deckLabels.setVisibility(View.GONE);
        final LinearLayout.LayoutParams deckLabelLp =
                new LinearLayout.LayoutParams(-1, -2);
        deckLabelLp.topMargin = dp(4);
        deckPlate.addView(deckLabels, deckLabelLp);
        deckCountLabel = engravedLabel("");
        deckLabels.addView(deckCountLabel,
                new LinearLayout.LayoutParams(dp(86), -2));
        deckShutterLabel = engravedLabel("快门");
        final LinearLayout.LayoutParams shutterLabelLp =
                new LinearLayout.LayoutParams(0, -2, 1f);
        shutterLabelLp.leftMargin = dp(10);
        shutterLabelLp.rightMargin = dp(10);
        deckLabels.addView(deckShutterLabel, shutterLabelLp);
        deckFilmLabel = engravedLabel("胶片抽屉");
        deckLabels.addView(deckFilmLabel,
                new LinearLayout.LayoutParams(dp(86), -2));
        final LinearLayout.LayoutParams deckPlateLp =
                new LinearLayout.LayoutParams(-1, -2);
        deckPlateLp.topMargin = dp(10);
        mainCol.addView(deckPlate, deckPlateLp);

        // --- sheets (empty until first opened) ---
        settingsSheet = new M3SheetView(this);
        settingsSheet.setTheme(theme);
        filmSheet = new M3SheetView(this);
        filmSheet.setTheme(theme);
        paperSheet = new M3SheetView(this);
        paperSheet.setTheme(theme);
        // The paper sheet is one level inside the film sheet: dismissing
        // it (pick, scrim, drag or Back) returns to the film sheet, so
        // film and paper can be picked in one drawer session. The film
        // sheet itself closes on its own scrim, Done pill or Back.
        paperSheet.setOnDismissListener(() -> {
            if (isFinishing() || isDestroyed()) return;
            showFilmSheet();
        });

        applySystemBars();
        // Born in the right skin, including the Console 2001 chassis /
        // carbon bar / LED windows that buildUi's plain fills do not
        // know about (retintPage is null-guarded throughout).
        retintPage();
        root.requestApplyInsets();
        // App-wide typography: Newsreader for every Latin/digit label.
        AppFonts.applyTo(root);
        // Retro chrome keeps its own faces (wordmark black, HUD/LED
        // mono), which the walk above just overwrote; re-apply.
        if (theme.console2001) retintPage();
        buildPermissionPanel(root);
        setContentView(root);
    }

    /** Build the no-permission panel (S-27): a centred card over the
     *  empty viewfinder, shown while the camera permission is missing.
     *  The settings button is the primary way back on a permanent
     *  denial; the retry button re-runs the request flow (which shows
     *  the settings sheet again when permanently denied). */
    private void buildPermissionPanel(android.widget.FrameLayout root) {
        final LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setPadding(dp(20), dp(20), dp(20), dp(20));
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.surfaceContainerHigh);
        bg.setCornerRadius(dp(16));
        panel.setBackground(bg);
        final TextView msg = new TextView(this);
        msg.setText("没有相机权限，无法取景和拍摄。");
        msg.setTextSize(15);
        msg.setTextColor(theme.onSurface);
        msg.setGravity(Gravity.CENTER);
        final LinearLayout.LayoutParams msgLp =
                new LinearLayout.LayoutParams(-1, -2);
        msgLp.bottomMargin = dp(16);
        panel.addView(msg, msgLp);
        final TextView settings = new TextView(this);
        settings.setText("去设置开启相机权限");
        settings.setTextSize(14);
        settings.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        settings.setGravity(Gravity.CENTER);
        settings.setTextColor(theme.onPrimary);
        final GradientDrawable settingsBg = new GradientDrawable();
        settingsBg.setColor(theme.primary);
        settingsBg.setCornerRadius(dp(20));
        settings.setBackground(settingsBg);
        settings.setOnClickListener(v -> PermissionRationale.openAppSettings(this));
        final LinearLayout.LayoutParams settingsLp =
                new LinearLayout.LayoutParams(-1, dp(44));
        settingsLp.bottomMargin = dp(10);
        panel.addView(settings, settingsLp);
        final TextView retry = tonalPill("重新申请权限");
        retry.setOnClickListener(v -> PermissionRationale.requestPermission(this, null,
                Manifest.permission.CAMERA, REQUEST_CAMERA_PERMISSION,
                "需要相机权限",
                "没有相机权限就没法取景和拍摄。去设置里打开相机权限后，重新进入相机页即可拍摄。"));
        panel.addView(retry, new LinearLayout.LayoutParams(-1, dp(44)));
        final android.widget.FrameLayout.LayoutParams lp =
                new android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        lp.leftMargin = dp(32);
        lp.rightMargin = dp(32);
        panel.setVisibility(View.GONE);
        root.addView(panel, lp);
        permissionPanel = panel;
    }

    /** Show the no-permission panel while the camera permission is
     *  missing, hide it once granted. */
    private void syncPermissionPanel() {
        if (permissionPanel == null) return;
        permissionPanel.setVisibility(permissionGranted ? View.GONE : View.VISIBLE);
    }

    /** A tonal pill button: panel fill, full capsule radius, onSurface
     *  text, no stroke (the tactile style does not use heavy outlines).
     *  Used for the sheets' "完成" pill and "关闭相机". */
    private TextView tonalPill(String text) {
        final TextView pill = new TextView(this);
        pill.setText(text);
        pill.setTextSize(13);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(14), 0, dp(14), 0);
        pill.setTextColor(theme.onSurface);
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.surfaceContainer);
        bg.setCornerRadius(dp(20));
        pill.setBackground(bg);
        return pill;
    }

    /** A small tonal chip for the settings-sheet option rows. */
    private TextView chipButton(String text) {
        final TextView chip = new TextView(this);
        chip.setText(text);
        chip.setTextSize(13);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(dp(12), dp(8), dp(12), dp(8));
        chip.setTextColor(theme.onSurfaceVariant);
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.surfaceContainer);
        bg.setCornerRadius(dp(12));
        chip.setBackground(bg);
        return chip;
    }

    /** Mark a settings chip selected (primaryContainer) or not. */
    private void setChipSelected(TextView chip, boolean selected) {
        if (chip == null) return;
        final GradientDrawable bg = new GradientDrawable();
        if (selected) {
            bg.setColor(theme.primaryContainer);
            chip.setTextColor(theme.onPrimaryContainer);
            chip.setTypeface(null, android.graphics.Typeface.BOLD);
        } else {
            bg.setColor(theme.surfaceContainer);
            chip.setTextColor(theme.onSurfaceVariant);
            chip.setTypeface(null, android.graphics.Typeface.NORMAL);
        }
        bg.setCornerRadius(dp(12));
        chip.setBackground(bg);
    }

    /** A section header inside a sheet. */
    private TextView sectionTitle(String text) {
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

    /** Size the viewfinder housing to the preview's DISPLAYED aspect, so
     *  the frame hugs the preview with no empty bands inside it. The
     *  aspect is the rotated (portrait 3:4) one once the camera opens
     *  (3:4 default before that). No-op until the housing has been
     *  measured. The prototype's fixed 3:3.55 is a demo ratio; the real
     *  preview is a 4:3 hardware stream, so the housing follows the
     *  preview -- cropping the frame to 3:3.55 would hide part of the
     *  shot. The housing keeps the prototype's 22dp radius and 14dp
     *  side margins. */
    private void layoutHousing() {
        if (finderHousing == null || housingContainer == null) return;
        final int cw = housingContainer.getWidth();
        final int ch = housingContainer.getHeight();
        if (cw <= 0) return;
        final float pad = finderHousing.getPaddingLeft()
                + finderHousing.getPaddingRight();
        final float aw = displayedPreviewWidth();
        final float ah = displayedPreviewHeight();
        int w = cw;
        int h = (int) ((w - pad) * ah / aw + pad);
        // Short screens (the retro plates eat vertical space): cap
        // the height at the container AND narrow the housing to the
        // same aspect, centred. Capping height alone left the screen
        // wider than the 3:4 preview, which AutoFitTextureView then
        // fit by height and left-aligned -- a pure-black strip down
        // the right side with the overlay spanning full width.
        if (ch > 0 && h > ch) {
            h = ch;
            w = (int) ((h - pad) * aw / ah + pad);
        }
        final FrameLayout.LayoutParams lp =
                (FrameLayout.LayoutParams) finderHousing.getLayoutParams();
        if (lp.width != w || lp.height != h
                || lp.gravity != Gravity.CENTER) {
            lp.width = w;
            lp.height = h;
            lp.gravity = Gravity.CENTER;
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

    /** Transient capture states ("拍摄中…", "渲染中…", failures) as a
     *  pill overlaid at the bottom of the viewfinder. The prototype has
     *  no status line under the viewfinder, so the idle "取景中" text
     *  is gone and the roll states live in the preview window; only
     *  these transient states show, and refreshRollUi hides the pill
     *  again once the page is idle. */
    private void setStatus(final String text) {
        if (statusPill == null) return;
        statusPill.setText(text);
        statusPill.setVisibility(View.VISIBLE);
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
        if (filmWindow == null || previewWindow == null) return;
        // Phase 6 (D3): the low-storage strip. refreshRollUi runs on
        // every resume and after every render, so no extra timer.
        if (storageBanner != null) {
            if (StorageGuard.isLowStorage(this)) {
                final long free = StorageGuard.availableBytes(this);
                storageBanner.setText("存储空间不足（剩余 "
                        + FilmRollStore.formatSize(Math.max(0, free))
                        + "），请先导出底片或清理照片。");
                storageBanner.setVisibility(View.VISIBLE);
            } else {
                storageBanner.setVisibility(View.GONE);
            }
        }
        // The transient capture pill hides once the page is idle again.
        if (statusPill != null && !rendering) {
            statusPill.setVisibility(View.GONE);
        }
        // The window shows the film the next shot (or the next roll)
        // starts on: the roll's film while shooting, the selected film
        // otherwise.
        final String film = realisticMode && currentRoll != null
                ? currentRoll.filmStock : selectedFilm;
        final FilmBoxArt.FilmInfo info = filmInfoFor(film);
        if (info != null) filmWindow.setInfo(info);
        previewWindow.setMode(realisticMode);
        // The viewfinder's single badge: engine + film, uppercase.
        if (vfBadge != null) {
            final String engine = FilmRollStore.getEngine(this)
                    == FilmRollStore.ENGINE_FOTUFILM ? "FOTUFILM" : "SPEKTRALAB";
            vfBadge.setText(engine + " · "
                    + (info == null ? "" : info.name.toUpperCase(
                            java.util.Locale.US)));
        }
        refreshRetroHud();
        if (!realisticMode) {
            if (!rendering && shutterView != null) shutterView.setEnabled(true);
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
            previewWindow.setRollCount(0, 0);
            previewWindow.setRollState("无卷");
            if (shutterView != null) shutterView.setEnabled(false);
            return;
        }
        previewWindow.setRollCount(currentRoll.currentCount, currentRoll.size);
        if (FilmRollStore.STATUS_SHOOTING.equals(currentRoll.status)) {
            previewWindow.setRollState("盲拍胶卷");
            if (!rendering && shutterView != null) shutterView.setEnabled(true);
        } else if (FilmRollStore.STATUS_READY_TO_DEVELOP.equals(currentRoll.status)) {
            previewWindow.setRollState("待冲洗");
            if (shutterView != null) shutterView.setEnabled(false);
        } else {
            previewWindow.setRollState("冲洗中");
            if (shutterView != null) shutterView.setEnabled(false);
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

    /** Load the last finished photo's thumbnail into the preview
     *  window, on a worker thread. Skips when the Uri has not changed
     *  since the last load; a stale load (a newer photo arrived first)
     *  never overwrites the newer thumbnail. */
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
                if (previewWindow == null || done == null) return;
                if (!doneUri.equals(CameraSettings.getLastFinishedUri(
                        CameraActivity.this))) return;
                previewWindow.setThumbnail(done);
            });
        }, "phase3-thumb").start();
    }

    // ------------------------------------------------------------------
    // Material You: film selection -- swipe the chip, or pick from the
    // film sheet. The engine switch (setEngine) is what changes engines;
    // stepping never jumps engines on its own.
    // ------------------------------------------------------------------

    /** The active engine's films as boxes, in display order. */
    private List<FilmBoxArt.FilmInfo> filmInfosForEngine() {
        if (FilmRollStore.getEngine(this) == FilmRollStore.ENGINE_FOTUFILM) {
            return FilmBoxArt.stocksToInfos(
                    fotuStocks == null ? new ArrayList<FotuFilm.Stock>()
                            : fotuStocks);
        }
        return FilmBoxArt.presetsToInfos(FilmPresets.all(this));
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

    /** Phase 4 (weather-develop): apply the scene recommendation for a
     *  snapshot. SpektraLab only -- the recommender's films are camera
     *  presets, and a Fotufilm roll must never be silently switched to
     *  another engine. The paper follows the film (paper-auto on), so
     *  selectFilm already resolves the recommendation's declared paper;
     *  no separate selectPaper call is needed (it would also toast).
     *  Runs with sceneApplying set, so this does not count as a manual
     *  override; a later hand tap still does. */
    private void applySceneRecommendation(WeatherSnapshot.Snapshot snapshot,
                                          boolean announce) {
        if (FilmRollStore.getEngine(this) == FilmRollStore.ENGINE_FOTUFILM) {
            if (announce) {
                Toast.makeText(getApplicationContext(),
                        "场景推荐只支持 SpektraLab 胶片。",
                        Toast.LENGTH_SHORT).show();
            }
            return;
        }
        final SceneRecommender.Recommendation rec =
                SceneRecommender.recommend(this, snapshot);
        if (rec == null) return;
        sceneApplying = true;
        try {
            FilmRollStore.setPaperAuto(this, true);
            selectFilm(rec.film, false);
        } finally {
            sceneApplying = false;
        }
        if (announce) {
            Toast.makeText(getApplicationContext(),
                    "已应用推荐：" + FilmPresets.byFilm(rec.film).displayName
                            + " — " + rec.reason,
                    Toast.LENGTH_SHORT).show();
        }
        refreshRollUi();
    }

    /** Apply a film choice: the next shot (or the next roll) starts on it,
     *  the shooting roll's film follows until developing, and the choice
     *  is persisted per engine. Called by the chip swipe, the film sheet,
     *  and the engine switch. */
    private void selectFilm(String stock, boolean announce) {
        if (stock == null) return;
        // Phase 4: a hand pick overrides the scene recommendation for
        // this session. Recommendation applies run with sceneApplying
        // set, so they do not trip this flag.
        if (!sceneApplying) sceneManualOverride = true;
        try {
            if (FotuFilm.isFotu(stock)) {
                selectedFilm = stock;
                selectedPaper = fotuMediumFor(stock);
                FilmRollStore.setFotuFilmPreset(this, stock);
            } else {
                final FilmPresets.Preset preset = FilmPresets.byFilm(stock);
                selectedFilm = preset.filmStock;
                FilmRollStore.setFilmPreset(this, stock);
                // The paper follows the film while auto; a hand-picked
                // paper survives when it still fits (the home editor's
                // rule). The shared store is the camera's shooting
                // selection: the shot carries its film/paper to the home
                // page in the result intent, so the editor adopts the
                // pair for that photo without reading the shared store.
                selectedPaper = FilmRollStore.effectivePaper(this, selectedFilm);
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
            if (info != null && filmWindow != null) filmWindow.setInfo(info);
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

    /** The paper/base the current selection prints on: the Fotufilm
     *  medium for a fotu stock, else the shared effective paper. */
    private String paperForFilm(String film) {
        if (FotuFilm.isFotu(film)) return fotuMediumFor(film);
        return FilmRollStore.effectivePaper(this, film);
    }

    /** The Fotufilm medium for a stock: the stored medium when the stock
     *  ships it, else the stock's default medium. */
    private String fotuMediumFor(String film) {
        final String id = FotuFilm.idOf(film);
        final String stored = FilmRollStore.getPaperPreset(this);
        if (stored != null && fotuStocks != null) {
            for (FotuFilm.Stock s : fotuStocks) {
                if (s.id.equals(id)) {
                    final java.util.List<String> media = FotuFilm.mediaFor(s);
                    if (media != null && media.contains(stored)) return stored;
                    break;
                }
            }
        }
        return FotuFilm.defaultMedium(id);
    }

    /** Apply a paper/base choice from the paper sheet. `auto` follows
     *  the film's declared paper; a hand-picked paper sticks until it
     *  stops fitting the film. A shooting (or ready) roll takes the new
     *  paper, like a film change. */
    private void selectPaper(String paper, boolean auto) {
        if (FotuFilm.isFotu(selectedFilm)) return;
        // Phase 4: a hand pick overrides the scene recommendation (see
        // selectFilm); a recommendation apply runs with sceneApplying set.
        if (!sceneApplying) sceneManualOverride = true;
        FilmRollStore.setPaperAuto(this, auto);
        if (!auto && paper != null) FilmRollStore.setPaperPreset(this, paper);
        selectedPaper = FilmRollStore.effectivePaper(this, selectedFilm);
        if (currentRoll != null
                && (FilmRollStore.STATUS_SHOOTING.equals(currentRoll.status)
                || FilmRollStore.STATUS_READY_TO_DEVELOP.equals(
                        currentRoll.status))) {
            try {
                FilmRollStore.setRollFilm(this, currentRoll.rollId,
                        selectedFilm, selectedPaper);
                currentRoll = FilmRollStore.getActiveRoll(this);
            } catch (IOException e) {
                Toast.makeText(getApplicationContext(), "切卷失败，请重试。",
                        Toast.LENGTH_SHORT).show();
            }
        }
        Toast.makeText(getApplicationContext(),
                "相纸：" + FilmPresets.paperLabel(this, selectedPaper)
                        + (FilmRollStore.isPaperAuto(this) ? "（随胶片）" : ""),
                Toast.LENGTH_SHORT).show();
        refreshRollUi();
        // The paper sheet's dismiss listener brings the film sheet
        // back, so film and paper can be picked in one drawer session.
        if (paperSheet != null) paperSheet.hide();
    }

    /** Apply a Fotufilm output medium from the medium sheet. The medium
     *  rides the same shared paper slot the home editor's medium picker
     *  writes, so both pages agree. */
    private void selectMedium(String medium) {
        if (medium == null || !FotuFilm.isFotu(selectedFilm)) return;
        // Phase 4: a hand pick overrides the scene recommendation (see
        // selectFilm).
        if (!sceneApplying) sceneManualOverride = true;
        FilmRollStore.setPaperAuto(this, false);
        FilmRollStore.setPaperPreset(this, medium);
        selectedPaper = medium;
        if (currentRoll != null
                && (FilmRollStore.STATUS_SHOOTING.equals(currentRoll.status)
                || FilmRollStore.STATUS_READY_TO_DEVELOP.equals(
                        currentRoll.status))) {
            try {
                FilmRollStore.setRollFilm(this, currentRoll.rollId,
                        selectedFilm, selectedPaper);
                currentRoll = FilmRollStore.getActiveRoll(this);
            } catch (IOException e) {
                Toast.makeText(getApplicationContext(), "切卷失败，请重试。",
                        Toast.LENGTH_SHORT).show();
            }
        }
        Toast.makeText(getApplicationContext(),
                "介质：" + FotuFilm.mediumLabel(medium),
                Toast.LENGTH_SHORT).show();
        refreshRollUi();
        // The paper sheet's dismiss listener brings the film sheet
        // back, so film and paper can be picked in one drawer session.
        if (paperSheet != null) paperSheet.hide();
    }

    /** The paper/base sheet (SpektraLab) or the medium sheet (Fotufilm),
     *  opened from the film sheet's paper row. The film sheet hides
     *  first: two bottom sheets do not stack. */
    private void showPaperSheet() {
        if (paperSheet == null) return;
        if (filmSheet != null) filmSheet.hide();
        if (FotuFilm.isFotu(selectedFilm)) buildMediumSheetContent();
        else buildPaperSheetContent();
        paperSheet.show((android.view.ViewGroup) rootView);
    }

    private void buildPaperSheetContent() {
        final android.widget.ScrollView scroll =
                new android.widget.ScrollView(this);
        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(14), dp(18), dp(26));
        scroll.addView(content,
                new android.widget.ScrollView.LayoutParams(-1, -2));
        final TextView title = new TextView(this);
        title.setText("选择相纸 / 拷贝片");
        title.setTextSize(16);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(theme.onSurface);
        final LinearLayout.LayoutParams titleLp =
                new LinearLayout.LayoutParams(-1, -2);
        titleLp.bottomMargin = dp(4);
        content.addView(title, titleLp);
        final TextView sub = new TextView(this);
        sub.setText(filmDisplayName(selectedFilm));
        sub.setTextSize(11);
        sub.setTextColor(theme.onSurfaceVariant);
        final LinearLayout.LayoutParams subLp =
                new LinearLayout.LayoutParams(-1, -2);
        subLp.bottomMargin = dp(12);
        content.addView(sub, subLp);
        final boolean auto = FilmRollStore.isPaperAuto(this);
        final String declared = FilmPresets.declaredPaper(this, selectedFilm);
        content.addView(paperRow("随胶卷自动匹配",
                declared == null ? "反转片直接扫描"
                        : "当前：" + FilmPresets.paperLabel(this, declared),
                auto, true, v -> selectPaper(null, true)));
        for (final FilmPresets.Paper p : FilmPresets.papers(this)) {
            final boolean fits = FilmPresets.paperFitsFilm(p.id,
                    FilmPresets.isMonochrome(selectedFilm));
            content.addView(paperRow(p.label, p.note,
                    !auto && p.id.equals(selectedPaper), fits,
                    v -> selectPaper(p.id, false)));
        }
        content.addView(paperRow("无相纸 · 直接看胶片",
                "胶片本身 · 橙片基 · 反相不还原",
                !auto && FilmPresets.PAPER_SCAN.equals(selectedPaper), true,
                v -> selectPaper(FilmPresets.PAPER_SCAN, false)));
        AppFonts.applyTo(scroll);
        paperSheet.setContent(scroll);
    }

    private void buildMediumSheetContent() {
        final android.widget.ScrollView scroll =
                new android.widget.ScrollView(this);
        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(14), dp(18), dp(26));
        scroll.addView(content,
                new android.widget.ScrollView.LayoutParams(-1, -2));
        final TextView title = new TextView(this);
        title.setText("fotufilm · 相纸 / 输出介质");
        title.setTextSize(16);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(theme.onSurface);
        final LinearLayout.LayoutParams titleLp =
                new LinearLayout.LayoutParams(-1, -2);
        titleLp.bottomMargin = dp(4);
        content.addView(title, titleLp);
        final TextView sub = new TextView(this);
        sub.setText(filmDisplayName(selectedFilm));
        sub.setTextSize(11);
        sub.setTextColor(theme.onSurfaceVariant);
        final LinearLayout.LayoutParams subLp =
                new LinearLayout.LayoutParams(-1, -2);
        subLp.bottomMargin = dp(12);
        content.addView(sub, subLp);
        FotuFilm.Stock stock = null;
        if (fotuStocks != null) {
            for (FotuFilm.Stock s : fotuStocks) {
                if (s.id.equals(FotuFilm.idOf(selectedFilm))) { stock = s; break; }
            }
        }
        if (stock != null) {
            for (final String medium : FotuFilm.mediaFor(stock)) {
                content.addView(paperRow(FotuFilm.mediumLabel(medium), null,
                        medium.equals(selectedPaper), true,
                        v -> selectMedium(medium)));
            }
        }
        AppFonts.applyTo(scroll);
        paperSheet.setContent(scroll);
    }

    /** One row of the paper/medium sheet: label, optional note, and a
     *  check on the current choice. A row that cannot apply to the film
     *  is dimmed and refuses with a toast instead of looking broken. */
    private LinearLayout paperRow(String label, String note,
            boolean checked, boolean enabled,
            android.view.View.OnClickListener onClick) {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4), dp(10), dp(4), dp(10));
        row.setAlpha(enabled ? 1f : 0.38f);
        final LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
        final TextView name = new TextView(this);
        name.setText(label);
        name.setTextSize(14);
        name.setTextColor(theme.onSurface);
        col.addView(name);
        if (note != null) {
            final TextView sub = new TextView(this);
            sub.setText(note);
            sub.setTextSize(11);
            sub.setTextColor(theme.onSurfaceVariant);
            col.addView(sub);
        }
        row.addView(col);
        final TextView mark = new TextView(this);
        mark.setText(checked ? "✓" : "");
        mark.setTextSize(16);
        mark.setTextColor(theme.primary);
        row.addView(mark);
        row.setOnClickListener(v -> {
            if (!enabled) {
                Toast.makeText(getApplicationContext(),
                        "这张相纸不适用这支胶片。",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            onClick.onClick(v);
        });
        return row;
    }

    /** The paper/base row at the top of the film sheet, next to the film
     *  thumbnails: the current paper (or medium), with a button to
     *  change it. A slide film is scanned, not printed, so its row is
     *  a fixed note instead of a button. */
    private LinearLayout buildPaperRow() {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.surfaceContainer);
        bg.setCornerRadius(dp(10));
        row.setBackground(bg);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        final LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
        final boolean fotu = FotuFilm.isFotu(selectedFilm);
        final boolean slide = !fotu
                && FilmPresets.isPositive(this, selectedFilm);
        final TextView caption = new TextView(this);
        caption.setText(fotu ? "介质" : "相纸");
        caption.setTextSize(10);
        caption.setTextColor(theme.onSurfaceVariant);
        col.addView(caption);
        final TextView value = new TextView(this);
        value.setText(slide ? "直接扫描（反转片）"
                : fotu ? FotuFilm.mediumLabel(selectedPaper)
                : FilmPresets.paperLabel(this, selectedPaper)
                        + (FilmRollStore.isPaperAuto(this) ? " · 随胶片" : ""));
        value.setTextSize(13);
        value.setTextColor(theme.onSurface);
        col.addView(value);
        row.addView(col);
        if (!slide) {
            final TextView change = tonalPill("更换");
            change.setOnClickListener(v -> showPaperSheet());
            row.addView(change);
            row.setOnClickListener(v -> showPaperSheet());
        }
        return row;
    }

    /** Phase 4 (weather-develop): the scene row at the top of the film
     *  sheet -- the current scene, the recommendation and its reason,
     *  with an "应用推荐" pill. SpektraLab only; the caller hides it
     *  for Fotufilm. The snapshot read is prefs-only, so rebuilding the
     *  sheet (every film tap) costs no network. */
    private LinearLayout buildSceneRow() {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.surfaceContainer);
        bg.setCornerRadius(dp(10));
        row.setBackground(bg);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        final LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
        final TextView caption = new TextView(this);
        caption.setText("场景推荐");
        caption.setTextSize(10);
        caption.setTextColor(theme.onSurfaceVariant);
        col.addView(caption);
        final TextView value = new TextView(this);
        value.setText(SceneRecommender.displayText(this,
                WeatherSnapshot.cachedOrFallback(this)));
        value.setTextSize(13);
        value.setTextColor(theme.onSurface);
        col.addView(value);
        row.addView(col);
        final TextView apply = tonalPill("应用推荐");
        apply.setOnClickListener(v -> {
            final int keepY = filmSheetScroll == null ? 0
                    : filmSheetScroll.getScrollY();
            applySceneRecommendation(
                    WeatherSnapshot.cachedOrFallback(this), true);
            if (filmSheet != null) {
                buildFilmSheetContent();
                if (filmSheetScroll != null) {
                    filmSheetScroll.post(() ->
                            filmSheetScroll.scrollTo(0, keepY));
                }
            }
        });
        row.addView(apply);
        return row;
    }

    /** Step one film in the active engine's list (+1 next, -1 previous),
     *  with wraparound. Called by the chip swipe. */
    private void stepFilm(int direction) {
        final List<FilmBoxArt.FilmInfo> list = filmInfos;
        if (list == null || list.isEmpty() || list.size() == 1) return;
        int at = -1;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).stockId.equals(selectedFilm)) {
                at = i;
                break;
            }
        }
        if (at < 0) at = 0;
        final int next = (at + direction + list.size()) % list.size();
        buzz(15);
        selectFilm(list.get(next).stockId, true);
    }

    /** The Fotufilm fallback: the catalog's first stock, or null when the
     *  catalog is empty (no Fotufilm stocks shipped). */
    private String fotuFallback() {
        if (fotuStocks == null || fotuStocks.isEmpty()) return null;
        return FotuFilm.PREFIX + fotuStocks.get(0).id;
    }

    /** Open the drawer for the active engine's films. */

    // ------------------------------------------------------------------
    // Phase 3: shooting controls. The dial, the switches and the chips
    // ------------------------------------------------------------------
    // Phase 3: shooting controls. The dial, the switches and the chips
    // call the setters below; syncAllControls brings every control's
    // position and visibility in line with the stored settings and the
    // device caps (readCaps). In manual exposure the AE-only controls
    // (exposure compensation, metering) stay visible but are dimmed and
    // refuse with a toast: hiding them would look like the page broke.
    // The flash is not one of them any more -- manual mode fires it as
    // a torch on the still, so its slider stays enabled.
    // ------------------------------------------------------------------

    /** Bring every control in line with the stored settings and the
     *  device caps. Called on entry, after the camera opens, and after
     *  any control changes. */
    /** Bring every control in line with the stored settings and the
     *  device caps (readCaps). Called on entry, after the camera opens,
     *  and after any control changes. In manual exposure the AE-only
     *  controls (exposure compensation, metering) stay visible but
     *  read "手动" and do nothing when tapped: hiding them would look
     *  like the row broke. The flash slider stays enabled in manual
     *  mode -- it fires as a torch on the still. */
    private void syncAllControls() {
        if (flashSlider == null || evDial == null) return;
        final boolean manual = CameraSettings.isManual(this);
        // Flash slider: state + enabled (manual exposure no longer
        // disables it -- the still fires it as a torch). On the front
        // camera without a flash unit the slider drives the screen
        // fill light instead, with its own session-only state.
        flashSlider.setState(effectiveFlashMode());
        flashSlider.setEnabled(hasFlash || frontFacing);
        // Engine switch: hidden when the Fotufilm catalog is empty.
        final boolean hasFotu = fotuStocks != null && !fotuStocks.isEmpty();
        engineSwitch.setVisibility(hasFotu ? View.VISIBLE : View.GONE);
        engineSwitch.setEngine(
                FilmRollStore.getEngine(this) == FilmRollStore.ENGINE_FOTUFILM
                        ? FilmRollStore.ENGINE_FOTUFILM
                        : FilmRollStore.ENGINE_SPEKTRALAB);
        // EV dial: steps within the device's range, value + manual state.
        syncEvDialRange();
        final float ev = CameraSettings.getEv(this);
        evDial.setValue(ev);
        evDial.setEnabled(!manual);
        if (evReadout != null) {
            evReadout.setText(manual ? "手动" : formatEvValue(ev));
        }
        // Zoom segmented: labels from the resolved lenses, selection from
        // the stored ratio. Front camera: a single disabled segment
        // (one lens, no focal stops) -- the rear table and the stored
        // ratio are left alone and come back on flip-back.
        if (zoomSwitch != null) {
            syncZoomSwitchLabels();
            int at = -1;
            // Phase 6: search the clamped value, not the raw stored one.
            // A legacy stored ratio the table no longer has (clipped
            // away, or sub-1x with no range) can never be found, and the
            // switch used to fall back to segment 0 -- the wrong lens.
            // clampZoom snaps to the table, so this always finds.
            if (!frontFacing) {
                final float stored =
                        clampZoom(CameraSettings.getZoomRatio(this));
                for (int i = 0; i < zoomRatios.length; i++) {
                    if (Math.abs(zoomRatios[i] - stored) < 0.05f) at = i;
                }
                zoomSwitch.setSelected(at < 0 ? 0 : at);
                syncZoomDisabledSegments();
            }
        }
        syncFlipButton();
        // Shutter-speed button: label from the stored speed.
        if (shutterSpeedButton != null) {
            shutterSpeedButton.setText(shutterSpeedText());
            shutterSpeedButton.setAlpha(manualSensor ? 1f : 0.45f);
        }
        refreshRetroHud();
        // Focus: the AF/MF toggle + the MF slider row (hidden when the
        // current lens cannot focus manually).
        syncFocusControls();
        // Overlay: grid + level.
        overlayView.setGridMode(CameraSettings.getGrid(this));
        overlayView.setLevelEnabled(CameraSettings.getLevel(this));
        // syncAllControls runs on every segment tap: rebuilding the
        // film catalog (57 stocks) and the whole settings sheet
        // (skin/slot/pattern rows) each time was main-thread jank
        // exactly when the preview was switching lenses. The catalog
        // only changes with the engine; the sheet is rebuilt fresh
        // on open, so it only needs syncing while it is showing.
        final int engine = FilmRollStore.getEngine(this);
        if (filmInfos == null || filmInfosEngine != engine) {
            filmInfos = filmInfosForEngine();
            filmInfosEngine = engine;
        }
        updateLevelSensor();
        if (settingsSheet != null && settingsSheet.isShowing()) {
            syncSettingsSheet();
        }
    }

    /** Phase 6: grey out the segments the device cannot use. A
     *  segment with no HAL zoom to reach it (sub-1x with no zoom-ratio
     *  range, or outside the range) stays visible (never hidden) so the
     *  layout does not shift, and a tap explains instead of selecting.
     *  The 1x anchor is never greyed: it is the camera itself, and the
     *  clip keeps it even when the HAL range starts above it.
     *  Four-segment design: no segment routes, so reachability is
     *  purely the HAL range (see segmentReachable). */
    private void syncZoomDisabledSegments() {
        if (zoomSwitch == null || frontFacing) return;
        final boolean[] disabled = new boolean[zoomRatios.length];
        final int anchor = anchorSegmentIndex();
        for (int i = 0; i < zoomRatios.length; i++) {
            disabled[i] = !segmentReachable(i) && i != anchor;
        }
        zoomSwitch.setDisabledSegments(disabled);
    }

    /** The zoom switch's labels for the current facing and skin.
     *  Rear: the focal table (ratio labels + mm sub-labels on the
     *  retro presets, mm labels otherwise). Front: one disabled
     *  segment naming the single front lens, in the same style --
     *  the row keeps its shape and the rear table is untouched.
     *  Called from syncAllControls and applyRetroLayout, so a skin
     *  toggle mid-front-session cannot resurrect the rear labels. */
    private void syncZoomSwitchLabels() {
        if (zoomSwitch == null) return;
        if (frontFacing) {
            if (retroLayout) {
                zoomSwitch.setFocalStyle(true, new String[]{"前置"});
                zoomSwitch.setLabels(new String[]{"1×"});
            } else {
                zoomSwitch.setFocalStyle(false, null);
                zoomSwitch.setLabels(new String[]{"前置 1×"});
            }
            zoomSwitch.setSelected(0);
            zoomSwitch.setDisabledSegments(new boolean[]{true});
            return;
        }
        if (retroLayout) {
            zoomSwitch.setFocalStyle(true, zoomLabels);
            zoomSwitch.setLabels(zoomRatioLabels());
        } else {
            zoomSwitch.setFocalStyle(false, null);
            zoomSwitch.setLabels(zoomLabels);
        }
    }

    /** The flip button's visibility and state: shown only when a
     *  front camera distinct from the rear main camera exists,
     *  dimmed while a flip is in flight or after the front camera
     *  failed to open this visit (the tap then explains instead of
     *  stacking a second open). The fill marks the front camera as
     *  active, like MF's selected state. */
    private void syncFlipButton() {
        if (flipButton == null) return;
        final boolean hasFront = frontId != null
                && !frontId.equals(mainId);
        flipButton.setVisibility(hasFront ? View.VISIBLE : View.GONE);
        // The flip slot is paid for by the shutter-speed rectangle
        // (and, retro, a slightly narrower AF/MF key): squeezed
        // while the flip button shows, full width back when the
        // device has no front camera. Focal segments untouched.
        if (shutterSpeedButton != null) {
            setLp(shutterSpeedButton,
                    hasFront ? dp(retroLayout ? 56 : 50)
                            : (retroLayout ? dp(72) : -2),
                    dp(zoomRowHeightDp()));
        }
        if (focusButton != null && retroLayout) {
            setLp(focusButton, dp(hasFront ? 38 : 44),
                    dp(zoomRowHeightDp()));
        }
        if (!hasFront) return;
        flipButton.setAlpha(flipInFlight || frontOpenFailed ? 0.38f : 1f);
        retintFlipButton();
    }

    /** Flip button colours for the current skin and facing: metal /
     *  tonal at rest (rear), selected fill while the front camera
     *  is active. */
    private void retintFlipButton() {
        if (flipButton == null) return;
        if (theme.console2001) {
            flipButton.setBackground(retroDrawable(
                    frontFacing ? Console2001Drawable.SELECTED
                            : Console2001Drawable.METAL, 8f));
            flipButton.setTextColor(frontFacing
                    ? theme.retroSelectedText() : theme.retroEngraved());
            if (frontFacing) {
                flipButton.setShadowLayer(dp(4f), 0f, 0f,
                        theme.retroWayfinding());
            } else {
                flipButton.setShadowLayer(0f, 0f, 0f, 0);
            }
        } else {
            final GradientDrawable bg = new GradientDrawable();
            if (frontFacing) {
                bg.setColor(theme.primaryContainer);
                flipButton.setTextColor(theme.onPrimaryContainer);
            } else {
                bg.setColor(theme.surfaceContainer);
                flipButton.setTextColor(theme.onSurface);
            }
            bg.setCornerRadius(dp(10));
            flipButton.setBackground(bg);
            flipButton.setShadowLayer(0f, 0f, 0f, 0);
        }
    }

    /** A tap on a greyed-out zoom segment: explain why this lens
     *  cannot be used here. */
    private void onDisabledZoomSegment(int i) {
        if (frontFacing) {
            Toast.makeText(getApplicationContext(),
                    "前置镜头只有一个焦段", Toast.LENGTH_SHORT).show();
            return;
        }
        final String msg;
        if (zoomRatios != null && i >= 0 && i < zoomRatios.length
                && zoomRatios[i] < 1f) {
            msg = "此设备超广角需系统变焦支持";
        } else {
            msg = "这个镜头在这台设备上不可用";
        }
        Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
    }

    /** The dial's steps, clipped to the device's EV range so it never
     *  offers a value setEv would clamp away. No-op until the caps are
     *  read (the full step list stays until then). */
    private void syncEvDialRange() {
        if (evDial == null) return;
        if (evRange == null || evStep == null) {
            evDial.setSteps(CameraSettings.EV_STEPS);
            return;
        }
        final float step = evStep.floatValue();
        final float lo = evRange.getLower() * step;
        final float hi = evRange.getUpper() * step;
        final java.util.ArrayList<Float> kept = new java.util.ArrayList<>();
        for (float s : CameraSettings.EV_STEPS) {
            if (s >= lo - 0.01f && s <= hi + 0.01f) kept.add(s);
        }
        if (kept.isEmpty()) {
            evDial.setSteps(CameraSettings.EV_STEPS);
            return;
        }
        final float[] steps = new float[kept.size()];
        for (int i = 0; i < kept.size(); i++) steps[i] = kept.get(i);
        evDial.setSteps(steps);
    }

    /** "±0.0" / "+0.3" / "-0.6": the EV badge's value, no "EV" suffix
     *  (the badge already says EV). */
    private static String formatEvValue(float ev) {
        if (Math.abs(ev) < 0.01f) return "±0.0";
        return String.format(java.util.Locale.US, "%s%.1f",
                ev > 0 ? "+" : "", ev);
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
        if (evReadout != null) evReadout.setText(formatEvValue(v));
        invalidateMetering();
        refreshPreview();
    }

    /** The flash choice the slider shows and the still obeys: the
     *  stored rear choice, except on a front camera without a flash
     *  unit, where the session-only screen-fill choice stands in --
     *  so flipping back restores the rear flash state exactly. */
    private int effectiveFlashMode() {
        if (frontFacing && !hasFlash) return frontFlashMode;
        return CameraSettings.getFlash(this);
    }

    private void setFlash(int flash) {
        if (flipInFlight) {
            // Caps still describe the previous facing until the new
            // camera opens; a flash tap now could write the rear
            // stored choice from the front side (or vice versa).
            Toast.makeText(getApplicationContext(),
                    "相机正在切换，稍等一下", Toast.LENGTH_SHORT).show();
            syncAllControls();
            return;
        }
        if (frontFacing && !hasFlash) {
            // No front flash unit: the slider drives the screen fill
            // light. The stored rear choice is not touched.
            frontFlashMode = flash;
            invalidateMetering();
            syncAllControls();
            return;
        }
        if (!hasFlash) {
            Toast.makeText(getApplicationContext(), "这台设备没有闪光灯。",
                    Toast.LENGTH_SHORT).show();
            syncAllControls();
            return;
        }
        // Low-light: manual exposure no longer blocks the flash. The
        // still fires it as a torch (see applyCaptureSettings); the old
        // refusal ("手动曝光下闪光灯不可用") is gone.
        CameraSettings.setFlash(this, flash);
        invalidateMetering();
        refreshPreview();
        syncAllControls();
    }

    private void setWb(int mode) {
        if (awbModes == null || awbModes.length == 0) return;
        if (!containsInt(awbModes, mode)) return;
        CameraSettings.setWb(this, mode);
        refreshPreview();
        syncSettingsSheet();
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
        invalidateMetering();
        refreshPreview();
        syncSettingsSheet();
    }

    private void setShutterNs(long ns) {
        if (!manualSensor || exposureRange == null) return;
        if (ns != CameraSettings.SHUTTER_AUTO && !inRange(exposureRange, ns)) return;
        CameraSettings.setShutterNs(this, ns);
        buzz(15);
        refreshPreview();
        syncAllControls();
        syncSettingsSheet();
    }

    /** "AUTO" / "1/125s": the shutter-speed button's label (the
     *  prototype's text, with the 's' the settings chips omit). */
    private String shutterSpeedText() {
        final long ns = CameraSettings.getShutterNs(this);
        if (ns == CameraSettings.SHUTTER_AUTO) return "AUTO";
        final String label = CameraSettings.shutterLabel(ns);
        return label.endsWith("s") ? label : label + "s";
    }

    /** Cycle the deck button through the prototype's speeds (AUTO,
     *  1/2000, 1/500, 1/125, 1/30, 1/8), skipping any the device
     *  cannot do. Tapping AUTO leaves manual exposure when ISO is
     *  auto too, exactly like picking "自动" in the settings sheet. */
    private void cycleShutterSpeed() {
        if (!manualSensor || exposureRange == null) {
            Toast.makeText(getApplicationContext(), "这台设备不支持手动快门。",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        final long current = CameraSettings.getShutterNs(this);
        int at = -1;
        for (int i = 0; i < CameraSettings.SHUTTER_CYCLE_NS.length; i++) {
            if (CameraSettings.SHUTTER_CYCLE_NS[i] == current) at = i;
        }
        for (int step = 1; step <= CameraSettings.SHUTTER_CYCLE_NS.length;
                step++) {
            final long next = CameraSettings.SHUTTER_CYCLE_NS[
                    (at + step) % CameraSettings.SHUTTER_CYCLE_NS.length];
            if (next == CameraSettings.SHUTTER_AUTO
                    || inRange(exposureRange, next)) {
                setShutterNs(next);
                return;
            }
        }
    }

    /** A short, clearly felt vibration for key actions (shutter fire,
     *  film/engine/zoom/shutter changes). The M3 controls already tick
     *  via performHapticFeedback; this is the stronger pulse the user
     *  asked for. No permission needed for the vibrator. */
    private void buzz(int ms) {
        try {
            final android.os.Vibrator v = (android.os.Vibrator)
                    getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            if (android.os.Build.VERSION.SDK_INT
                    >= android.os.Build.VERSION_CODES.O) {
                v.vibrate(android.os.VibrationEffect.createOneShot(ms,
                        android.os.VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                v.vibrate(ms);
            }
        } catch (Throwable ignored) {
        }
    }

    private void setIso(int iso) {
        if (!manualSensor || isoRange == null) return;
        if (iso != CameraSettings.ISO_AUTO && !inRangeInt(isoRange, iso)) return;
        CameraSettings.setIso(this, iso);
        refreshPreview();
        syncAllControls();
        syncSettingsSheet();
    }

    /** The max ISO the capped auto exposure may use (see
     *  cappedAutoExposure). A lower cap trades a darker frame for
     *  less noise in the dark; the shutter floor stays 1/4 s either
     *  way. The metering is invalidated so the capped preview
     *  re-exposes from the new cap within one frame. */
    private void setMaxIso(int maxIso) {
        if (!CameraSettings.isValidMaxIso(maxIso)) return;
        CameraSettings.setMaxIso(this, maxIso);
        invalidateMetering();
        refreshPreview();
        syncSettingsSheet();
    }

    /** Switch the zoom ratio (Google Camera style). Four-segment
     *  design: a segment switch only changes the ratio -- the session
     *  is never rebuilt and no physical lens is ever specified; the
     *  scheduled preview refresh below re-issues the request with the
     *  new ratio on the same logical session, and the HAL itself
     *  decides which physical lens takes the shot. A tap mid-capture
     *  is refused: the shot in flight must keep the ratio it started
     *  with. */
    private void setZoomRatio(float ratio) {
        if (frontFacing) {
            // One front lens, no focal segments: the segment is
            // disabled in the UI, and this guard keeps any other
            // caller from writing the rear stored ratio from here.
            syncAllControls();
            return;
        }
        if (rendering) {
            Toast.makeText(getApplicationContext(), "拍摄中，稍后再切镜头",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        if (cameraOpening) {
            // The camera is still opening: a lens switch now would
            // close nothing (no camera yet) and start a second open
            // while the first is in flight -- the two opens would
            // fight over one cameraDevice. The stored ratio is left
            // alone; the tap is simply too early.
            Toast.makeText(getApplicationContext(), "相机正在打开，稍后再切镜头",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        final float clamped = clampZoom(ratio);
        // Tapping the segment already in use changes nothing: no
        // request re-issue, no metering disturbance, no buzz. (Only
        // once a session exists -- before that the stored ratio may
        // not have reached the HAL yet.)
        if (captureSession != null && !sessionConfiguring
                && Math.abs(clamped - zoomFactor) < 0.01f) {
            syncAllControls();
            return;
        }
        // fix108: a direct tap supersedes any queued target.
        pendingZoomRatio = Float.NaN;
        if (sessionConfiguring) {
            // A session is still configuring (~500 ms window): a
            // second rebuild now would swap previewSurface under the
            // first session's onConfigured and crash it (see
            // sessionGeneration). Queue the latest target instead --
            // onConfigured applies it once the current session
            // settles. The segment UI already shows the tapped
            // segment; the lens follows within one configuration.
            pendingZoomRatio = clamped;
            return;
        }
        CameraSettings.setZoomRatio(this, clamped);
        zoomFactor = clamped;
        lastZoomSwitchAtMs = System.currentTimeMillis();
        // Deliberately no invalidateMetering() here. It used to force
        // the capped (dark-scene) preview to re-meter on the very
        // next frame: an AE-on burst fired mid lens-switch, whose
        // first frames blow out while the HAL's AE restarts from the
        // manual capped values -- the white flash on every segment
        // tap indoors. The metered exposure value barely changes
        // across segments (same scene; 1x<->2x is the same lens),
        // so the capped values stay valid and the regular re-meter
        // interval refreshes them once the switch has settled. In
        // AE-on preview the HAL meters continuously anyway.
        // Phase 6 lens diagnosis: the next preview result logs which
        // physical lens the HAL actually switched to for this segment.
        lensDiagPendingZoom = true;
        // The tap-focus lock was computed inside the old zoom crop; a
        // new zoom makes it stale, so it is dropped (continuous AF
        // resumes) and the box goes away.
        tapFocusRegions = null;
        focusTapRegions = null;
        focusTapInFlight = false;
        if (overlayView != null) overlayView.hideFocusBox();
        buzz(15);
        switchLensForZoom();
        // The lens may have changed the flash/MF availability; sync
        // after the switch, not before, so the controls read the new
        // lens's caps.
        syncAllControls();
        scheduleZoomRefresh();
    }

    /** Four-segment design: a segment switch only changes the zoom
     *  ratio -- nothing to do here. The ratio was already stored by
     *  setZoomRatio, and the scheduled preview refresh re-issues the
     *  request with the new CONTROL_ZOOM_RATIO (or crop region below
     *  API 30) on the same logical session, like Open Camera's zoom
     *  slider; the HAL itself decides which physical lens takes the
     *  shot. Routing a session to a physical lens on an already-open
     *  device errored the Xiaomi HAL on every switch (builds
     *  #111/#112), so the routing machinery was deleted. Runs on the
     *  main thread. */
    private void switchLensForZoom() {
        // Intentionally empty: zoomFactor is already stored, and the
        // preview refresh applies it.
    }

    /** Phase 6: zoom throttle, leading-edge. A fast swipe across the
     *  segments fires setZoomRatio once per segment, and re-issuing
     *  the preview request for each one made the HAL queue them and
     *  the viewfinder lag a segment behind the finger. But delaying
     *  every lone tap by the full window also read as lag, so: a tap
     *  at least 80 ms after the last refresh refreshes immediately,
     *  and only taps inside that window coalesce into one trailing
     *  refresh, which reads the current settings when it runs and
     *  so always lands on the latest ratio. */
    private void scheduleZoomRefresh() {
        final long now = System.currentTimeMillis();
        if (!zoomRefreshPending && now - lastZoomRefreshAtMs >= 80L) {
            lastZoomRefreshAtMs = now;
            refreshPreview();
            return;
        }
        if (zoomRefreshPending) return;
        zoomRefreshPending = true;
        mainHandler.postDelayed(() -> {
            zoomRefreshPending = false;
            lastZoomRefreshAtMs = System.currentTimeMillis();
            refreshPreview();
        }, 80);
    }

    /** Clamp a zoom ratio to the available lenses and the device's
     *  zoom limits (the CONTROL_ZOOM_RATIO range when offered,
     *  otherwise the max digital zoom).
     *
     * <p>Phase 6: the result is always a table entry. A stored ratio
     *  the table no longer has (a 5x the HAL range clipped away, a
     *  0.6x on a device with no zoom-ratio range) used to survive the
     *  clamp and then miss syncAllControls' 0.05-tolerance search, so
     *  the switch showed the wrong segment -- or, below 1x with no
     *  range, silently did nothing at all. Snapping to the nearest
     *  in-range table entry makes the UI segment, the persisted value,
     *  zoomFactor and currentMinFocus one table. Without a zoom-ratio
     *  range there is no sub-1x: the HAL cannot switch lenses, and a
     *  crop can only zoom in.
     *
     * <p>Four-segment design: the snap is against the raw ratio, not
     *  the HAL-clamped one -- a 0.6x behind a 1..10 HAL range would
     *  otherwise clamp to 1.0 first and snap to the wrong segment.
     *  No segment routes any more, so every candidate must be in
     *  range (same 0.05 window as the clip); the nearest in-range
     *  entry to an out-of-range ratio is the same as to its clamped
     *  value. */
    private float clampZoom(float ratio) {
        // Front camera: a single lens at its native ratio. The rear
        // table and HAL range must not snap the front shot (or the
        // stored rear ratio) to a rear segment.
        if (frontFacing) return 1f;
        float lo = 1f;
        float hi = maxZoom > 1f ? maxZoom : 1f;
        if (zoomRatioRange != null) {
            lo = zoomRatioRange.getLower();
            hi = zoomRatioRange.getUpper();
        }
        if (hi < lo) hi = lo;
        if (zoomRatios != null && zoomRatios.length > 0) {
            float best = -1f;
            float bestDiff = Float.MAX_VALUE;
            for (int i = 0; i < zoomRatios.length; i++) {
                final float r = zoomRatios[i];
                // Four-segment design: no segment routes, so every
                // candidate must be inside the HAL range (same 0.05
                // window as the clip).
                if (r < lo - 0.05f || r > hi + 0.05f) continue;
                final float d = Math.abs(r - ratio);
                if (d < bestDiff) {
                    bestDiff = d;
                    best = r;
                }
            }
            if (best > 0f) return best;
        }
        return Math.max(lo, Math.min(hi, ratio));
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
        selectedPaper = paperForFilm(selectedFilm);
        buzz(15);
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
        syncSettingsSheet();
    }

    /** Re-tint the page from the current skin. The sheets are hidden
     *  and rebuilt on next open, so they never hold stale colours. */
    private void applyTheme() {
        retintPage();
        if (settingsSheet != null && settingsSheet.isShowing()) {
            settingsSheet.hide();
            settingsBuilt = false;
        }
        if (colorPickerSheet != null && colorPickerSheet.isShowing()) {
            colorPickerSheet.hide();
        }
        if (slotEditorSheet != null && slotEditorSheet.isShowing()) {
            slotEditorSheet.hide();
        }
        if (filmSheet != null && filmSheet.isShowing()) filmSheet.hide();
        syncAllControls();
        refreshRollUi();
    }

    /** Re-tints the camera page from the current skin without closing
     *  any sheet. applyTheme() calls this for a full re-theme; the
     *  custom colour picker also calls it, so a saved custom colour
     *  shows on the page at once while the settings sheet stays open
     *  for the next colour. */

    /** Engraved plate label (retro presets): 9sp bold, wide tracking,
     *  centred; colour/shadow set in retintPage. */
    private TextView engravedLabel(String text) {
        final TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(9);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setLetterSpacing(0.12f);
        t.setPadding(0, 0, 0, dp(2));
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        engravedLabels.add(t);
        return t;
    }

    /** Retro HUD corner text: mono bold wayfinding with glow. */
    private TextView hudText() {
        final TextView t = new TextView(this);
        t.setTextSize(12.5f);
        t.setTypeface(android.graphics.Typeface.MONOSPACE,
                android.graphics.Typeface.BOLD);
        t.setLetterSpacing(0.06f);
        t.setVisibility(View.GONE);
        return t;
    }

    /** EV step button (-/+): metal plate button, sinks on press via
     *  the pressed-state background swap in retintPage. Hidden until
     *  a retro preset shows it. */
    private TextView retroStepButton(String text, final int dir) {
        final TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(17);
        b.setTypeface(null, android.graphics.Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setVisibility(View.GONE);
        b.setOnClickListener(v -> {
            v.performHapticFeedback(
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            stepEv(dir);
        });
        return b;
    }

    /** Step EV one dial step in {@code dir} through the same setEv
     *  path the wheel drag uses (clamps, metering, preview). */
    private void stepEv(int dir) {
        if (CameraSettings.isManual(this)) return;
        final float[] steps = CameraSettings.EV_STEPS;
        final float cur = CameraSettings.getEv(this);
        int at = 0;
        float best = Float.MAX_VALUE;
        for (int i = 0; i < steps.length; i++) {
            final float d = Math.abs(steps[i] - cur);
            if (d < best) {
                best = d;
                at = i;
            }
        }
        final int next = Math.max(0, Math.min(steps.length - 1, at + dir));
        if (next == at) return;
        setEv(steps[next]);
        if (evDial != null) evDial.setValue(steps[next]);
    }

    private void applyMainColPadding() {
        if (mainColView == null) return;
        // TALL trims side padding so the housing (width-limited at
        // 21:9) grows a little; SHORT trims bottom padding so the
        // deck keeps its reach. STANDARD keeps the original values.
        final int side = retroLayout
                ? (layoutTier == TIER_TALL || layoutTier == TIER_SHORT
                        ? 16 : 20)
                : (layoutTier == TIER_TALL || layoutTier == TIER_SHORT
                        ? 12 : 14);
        final int bottom = layoutTier == TIER_SHORT ? 10
                : layoutTier == TIER_TALL ? (retroLayout ? 20 : 22)
                : (retroLayout ? 16 : 18);
        if (retroLayout) {
            mainColView.setPadding(dp(side), lastInsetTop + dp(8),
                    dp(side), dp(bottom) + lastInsetBottom);
        } else {
            mainColView.setPadding(dp(side), lastInsetTop, dp(side),
                    dp(bottom) + lastInsetBottom);
        }
    }

    /** Focal-row height for the current skin + tier. Shared by
     *  applyRetroLayout, applyAdaptiveLayout and syncFlipButton so
     *  no path resurrects the standard height on a tall/short
     *  window. */
    private int zoomRowHeightDp() {
        if (retroLayout) {
            return layoutTier == TIER_TALL ? 46
                    : layoutTier == TIER_SHORT ? 36 : 42;
        }
        return layoutTier == TIER_TALL ? 34
                : layoutTier == TIER_SHORT ? 28 : 30;
    }

    /** Re-tier from the window size in dp. Thresholds: WIDE at
     *  600dp width (Material compact/medium boundary); SHORT under
     *  640dp height or flatter than 1.9 (landscape, split-screen);
     *  TALL at 2.28+ height/width (21:9 = 2.33; 20:9 = 2.22 stays
     *  STANDARD, so the Xiaomi 15 look is untouched). */
    private void updateLayoutTier(int wPx, int hPx) {
        if (wPx <= 0 || hPx <= 0) return;
        final float density =
                getResources().getDisplayMetrics().density;
        final float w = wPx / density;
        final float h = hPx / density;
        final int tier = w >= 600f ? TIER_WIDE
                : (h < 640f || h / w < 1.9f) ? TIER_SHORT
                : h / w >= 2.28f ? TIER_TALL
                : TIER_STANDARD;
        if (tier == layoutTier) return;
        layoutTier = tier;
        applyMainColPadding();
        applyAdaptiveLayout();
        layoutHousing();
    }

    private static void setTopMargin(View v, int marginPx) {
        if (v == null) return;
        final LinearLayout.LayoutParams lp =
                (LinearLayout.LayoutParams) v.getLayoutParams();
        if (lp == null || lp.topMargin == marginPx) return;
        lp.topMargin = marginPx;
        v.setLayoutParams(lp);
    }

    private static void setBottomMargin(View v, int marginPx) {
        if (v == null) return;
        final LinearLayout.LayoutParams lp =
                (LinearLayout.LayoutParams) v.getLayoutParams();
        if (lp == null || lp.bottomMargin == marginPx) return;
        lp.bottomMargin = marginPx;
        v.setLayoutParams(lp);
    }

    /** Apply the current tier's size/spacing overrides on top of
     *  the skin layout. Called at the end of applyRetroLayout (skin
     *  toggle keeps the tier) and on every tier change. STANDARD
     *  writes back exactly the original sizes, so returning from
     *  another tier restores the baseline layout. The housing
     *  itself needs no tier logic: layoutHousing already fits it
     *  to the preview aspect inside whatever container height the
     *  tier leaves, bezel exact, no black bars. */
    private void applyAdaptiveLayout() {
        final boolean tall = layoutTier == TIER_TALL;
        final boolean shrt = layoutTier == TIER_SHORT;
        final boolean retro = retroLayout;
        // WIDE: cap the column at 480dp centred; plates, housing
        // and focal row stop stretching across a foldable/tablet.
        if (mainColView != null) {
            final FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams)
                    mainColView.getLayoutParams();
            final int wantW = layoutTier == TIER_WIDE ? dp(480) : -1;
            if (lp.width != wantW) {
                lp.width = wantW;
                lp.gravity = Gravity.CENTER_HORIZONTAL;
                mainColView.setLayoutParams(lp);
            }
        }
        if (wordmarkBar != null) {
            setLp(wordmarkBar, -1, dp(tall ? 56 : shrt ? 36 : 48));
        }
        // Engraved labels are the first thing SHORT drops; the
        // controls themselves keep full touch height where it
        // matters (focal row, shutter).
        final int labelVis = retro && !shrt
                ? View.VISIBLE : View.GONE;
        if (controlsLabels != null) {
            controlsLabels.setVisibility(labelVis);
        }
        if (deckLabels != null) deckLabels.setVisibility(labelVis);
        if (evScaleRow != null) evScaleRow.setVisibility(labelVis);
        // Plate padding (retro only; standard skins stay bare).
        for (LinearLayout plate : new LinearLayout[]{controlsPlate,
                evPlate, focalPlate, deckPlate}) {
            if (plate == null) continue;
            if (retro) {
                plate.setPadding(dp(shrt ? 8 : 10),
                        dp(shrt ? 6 : tall ? 11 : 9),
                        dp(shrt ? 8 : 10),
                        dp(shrt ? 6 : tall ? 11 : 9));
            } else {
                plate.setPadding(0, 0, 0, 0);
            }
        }
        // Vertical rhythm: TALL spreads its surplus across every
        // gap instead of pooling it around the housing; SHORT
        // tightens every gap.
        setTopMargin(controlsPlate,
                dp(retro ? (tall ? 14 : shrt ? 6 : 10) : 0));
        setBottomMargin(controlsPlate,
                dp(retro ? 0 : (tall ? 16 : shrt ? 6 : 10)));
        setTopMargin(housingContainer,
                dp(retro ? (tall ? 18 : shrt ? 6 : 10)
                        : (tall ? 8 : 0)));
        setTopMargin(evPlate, dp(tall ? 18 : shrt ? 6 : 10));
        setTopMargin(focalPlate,
                dp(retro ? (tall ? 16 : shrt ? 6 : 10)
                        : (tall ? 14 : shrt ? 6 : 8)));
        setTopMargin(mfRow, dp(tall ? 12 : shrt ? 6 : 8));
        setTopMargin(deckPlate, dp(tall ? 18 : shrt ? 6 : 10));
        // Top bar.
        final int topH = retro ? (tall ? 38 : shrt ? 30 : 34)
                : (tall ? 40 : shrt ? 30 : 36);
        if (topBarView != null) setLp(topBarView, -1, dp(topH));
        if (flashSlider != null) {
            setLp(flashSlider, dp(retro ? 58 : 78), dp(topH));
        }
        if (engineSwitch != null) setLp(engineSwitch, 0, dp(topH));
        if (settingsButton != null) {
            setLp(settingsButton, dp(retro ? 44 : 36), dp(topH));
        }
        // EV row.
        final int evH = retro ? (tall ? 46 : shrt ? 34 : 42)
                : (tall ? 42 : shrt ? 32 : 38);
        if (evRowView != null) setLp(evRowView, -1, dp(evH));
        if (evDial != null) {
            setLp(evDial, -1, dp(retro
                    ? (tall ? 28 : shrt ? 20 : 24)
                    : (tall ? 40 : shrt ? 30 : 36)));
        }
        final int stepH = tall ? 44 : shrt ? 32 : 40;
        if (evMinusButton != null) {
            setLp(evMinusButton, dp(38), dp(stepH));
        }
        if (evPlusButton != null) {
            setLp(evPlusButton, dp(38), dp(stepH));
        }
        if (retro && evReadout != null
                && evReadout.getParent() == evRowView) {
            setLp(evReadout, dp(76), dp(stepH));
        }
        // Focal row: heights follow the tier; widths (segments,
        // squeezed speed rectangle, flip slot, AF/MF) never change,
        // so labels cannot overflow from a tier switch.
        final int zoomH = zoomRowHeightDp();
        if (zoomRowView != null) setLp(zoomRowView, -1, dp(zoomH));
        if (zoomSwitch != null) setLp(zoomSwitch, 0, dp(zoomH));
        final boolean flipShown = flipButton != null
                && flipButton.getVisibility() == View.VISIBLE;
        if (shutterSpeedButton != null) {
            setLp(shutterSpeedButton,
                    flipShown ? dp(retro ? 56 : 50)
                            : (retro ? dp(72) : -2),
                    dp(zoomH));
        }
        if (focusButton != null) {
            setLp(focusButton,
                    retro ? dp(flipShown ? 38 : 44) : -2, dp(zoomH));
        }
        if (flipButton != null) {
            setLp(flipButton, dp(retro ? 34 : 32), dp(zoomH));
        }
        // Deck: TALL grows the shutter and windows, SHORT shrinks
        // them but keeps the shutter the biggest target on screen.
        if (deckView != null) {
            setLp(deckView, -1, dp(retro
                    ? (tall ? 88 : shrt ? 60 : 78)
                    : (tall ? 76 : shrt ? 56 : 68)));
        }
        final int winH = retro ? (tall ? 50 : shrt ? 36 : 42)
                : (tall ? 70 : shrt ? 50 : 62);
        if (previewWindow != null) {
            setLp(previewWindow, dp(retro ? 86 : 62), dp(winH));
        }
        if (filmWindow != null) setLp(filmWindow, dp(86), dp(winH));
        if (shutterView != null) {
            setLp(shutterView, 0, dp(retro
                    ? (tall ? 88 : shrt ? 60 : 78)
                    : (tall ? 72 : shrt ? 54 : 64)));
        }
    }

    private Console2001Drawable retroDrawable(int kind, float radiusDp) {
        return new Console2001Drawable(this, kind, radiusDp, false,
                Console2001Drawable.variantOf(theme));
    }

    private void setPlate(LinearLayout plate, boolean retro) {
        if (plate == null) return;
        if (retro) {
            plate.setBackground(retroDrawable(
                    Console2001Drawable.PLATE_INNER, 12f));
            plate.setPadding(dp(10), dp(9), dp(10), dp(9));
        } else {
            plate.setBackground(null);
            plate.setPadding(0, 0, 0, 0);
        }
    }

    private static void setLp(View v, int w, int h) {
        final LinearLayout.LayoutParams lp =
                (LinearLayout.LayoutParams) v.getLayoutParams();
        if (lp == null) return;
        // setLayoutParams requestLayouts the whole page; sync paths
        // call this with the same size on every segment tap.
        if (lp.width == w && lp.height == h) return;
        lp.width = w;
        lp.height = h;
        v.setLayoutParams(lp);
    }

    /** Switch the page chrome between the retro-hardware layout
     *  (Console 2001 / Cream Console: wordmark bar, plates, engraved
     *  labels, HUD) and the standard tactile layout. The same control
     *  views and listeners serve both; only sizes, visibility and
     *  plate backgrounds change, so toggling skins live never loses
     *  camera state. */
    private void applyRetroLayout(boolean retro) {
        retroLayout = retro;
        applyMainColPadding();
        if (wordmarkBar != null) {
            wordmarkBar.setVisibility(retro ? View.VISIBLE : View.GONE);
            if (retro) {
                wordmarkBar.setBackground(retroDrawable(
                        Console2001Drawable.TOPBAR, 10f));
                final android.text.SpannableString wm =
                        new android.text.SpannableString("SPEKTRALAB");
                wm.setSpan(new android.text.style.ForegroundColorSpan(
                        theme.retroWayfinding()), 7, 10,
                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                wordmarkText.setTypeface(
                        android.graphics.Typeface.create(
                                "sans-serif-black",
                                android.graphics.Typeface.BOLD));
                wordmarkText.setText(wm);
                wordmarkText.setTextColor(theme.retroPale());
                wordmarkText.setShadowLayer(dp(1.5f), dp(1.5f), dp(1.5f),
                        theme.creamConsole ? 0xFF7A3A10 : 0xFF232C5C);
                wordmarkTag.setText(theme.creamConsole
                        ? "CREAM\nCONSOLE" : "CONSOLE-2001\nSKIN");
                wordmarkTag.setTextColor(theme.creamConsole
                        ? 0xFFE8C9A3 : 0xFF9FB0E8);
                final GradientDrawable led = new GradientDrawable();
                led.setShape(GradientDrawable.OVAL);
                led.setColor(theme.retroWayfinding());
                wordmarkLed.setBackground(led);
            }
        }
        setPlate(controlsPlate, retro);
        setPlate(evPlate, retro);
        setPlate(focalPlate, retro);
        setPlate(deckPlate, retro);
        if (controlsLabels != null) {
            controlsLabels.setVisibility(retro ? View.VISIBLE : View.GONE);
        }
        if (deckLabels != null) {
            deckLabels.setVisibility(retro ? View.VISIBLE : View.GONE);
        }
        // Plate margins: retro plates stack with 10dp gaps; standard
        // layout keeps the exact original row margins.
        if (controlsPlate != null) {
            final LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams)
                    controlsPlate.getLayoutParams();
            lp.topMargin = retro ? dp(10) : 0;
            lp.bottomMargin = retro ? 0 : dp(10);
            controlsPlate.setLayoutParams(lp);
        }
        if (housingContainer != null) {
            final LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams)
                    housingContainer.getLayoutParams();
            lp.topMargin = retro ? dp(10) : 0;
            housingContainer.setLayoutParams(lp);
        }
        if (focalPlate != null) {
            final LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams)
                    focalPlate.getLayoutParams();
            lp.topMargin = retro ? dp(10) : dp(8);
            focalPlate.setLayoutParams(lp);
        }
        // Controls row sizes.
        if (topBarView != null) setLp(topBarView, -1, dp(retro ? 34 : 36));
        if (flashSlider != null) {
            setLp(flashSlider, dp(retro ? 58 : 78), dp(retro ? 34 : 36));
        }
        if (engineSwitch != null) {
            setLp(engineSwitch, 0, dp(retro ? 34 : 36));
        }
        if (settingsButton != null) {
            setLp(settingsButton, dp(retro ? 44 : 36),
                    dp(retro ? 34 : 36));
        }
        // EV row: badge <-> step buttons + scale + LED readout slot.
        if (evBadgeView != null) {
            evBadgeView.setVisibility(retro ? View.GONE : View.VISIBLE);
        }
        if (evMinusButton != null) {
            evMinusButton.setVisibility(retro ? View.VISIBLE : View.GONE);
        }
        if (evPlusButton != null) {
            evPlusButton.setVisibility(retro ? View.VISIBLE : View.GONE);
        }
        if (evScaleRow != null) {
            evScaleRow.setVisibility(retro ? View.VISIBLE : View.GONE);
        }
        if (evRowView != null) setLp(evRowView, -1, dp(retro ? 42 : 38));
        if (evDial != null) setLp(evDial, -1, dp(retro ? 24 : 36));
        if (evMainCol != null) {
            final LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams)
                    evMainCol.getLayoutParams();
            lp.leftMargin = dp(retro ? 8 : 10);
            evMainCol.setLayoutParams(lp);
        }
        if (evReadout != null && evRowView != null && evBadgeView != null) {
            final android.view.ViewParent parent = evReadout.getParent();
            if (retro && parent == evBadgeView) {
                evBadgeView.removeView(evReadout);
                final LinearLayout.LayoutParams lp =
                        new LinearLayout.LayoutParams(dp(76), dp(40));
                lp.leftMargin = dp(8);
                evRowView.addView(evReadout, lp);
                evReadout.setGravity(Gravity.CENTER);
                evReadout.setTextSize(14);
                evReadout.setTypeface(android.graphics.Typeface.MONOSPACE,
                        android.graphics.Typeface.BOLD);
            } else if (!retro && parent == evRowView) {
                evRowView.removeView(evReadout);
                final LinearLayout.LayoutParams lp =
                        new LinearLayout.LayoutParams(-2, -2);
                lp.leftMargin = dp(4);
                evBadgeView.addView(evReadout, lp);
                evReadout.setGravity(Gravity.NO_GRAVITY);
                evReadout.setTextSize(12);
                evReadout.setTypeface(null,
                        android.graphics.Typeface.BOLD);
                AppFonts.applyTo(evReadout);
            }
        }
        // Focal row.
        if (zoomRowView != null) {
            setLp(zoomRowView, -1, dp(zoomRowHeightDp()));
        }
        if (zoomSwitch != null) {
            setLp(zoomSwitch, 0, dp(zoomRowHeightDp()));
            // Front-aware: a skin toggle on the front camera keeps
            // the single front segment, never the rear table.
            syncZoomSwitchLabels();
        }
        // Flip button beside the shutter-speed rectangle: the
        // rectangle (retro 72dp, standard wrap ~64dp) is squeezed
        // to pay for the flip slot; focal segments keep their
        // width. No front camera: full width back (syncFlipButton
        // applies the same rule when front availability resolves).
        final boolean flipShown = flipButton != null
                && flipButton.getVisibility() == View.VISIBLE;
        if (shutterSpeedButton != null) {
            setLp(shutterSpeedButton,
                    flipShown ? dp(retro ? 56 : 50)
                            : (retro ? dp(72) : -2),
                    dp(zoomRowHeightDp()));
            // 12sp retro so the longest label (1/2000s, mono)
            // still fits the squeezed 56dp rectangle.
            shutterSpeedButton.setTextSize(retro ? 12 : 11);
            shutterSpeedButton.setTypeface(retro
                    ? android.graphics.Typeface.MONOSPACE
                    : null, android.graphics.Typeface.BOLD);
            if (!retro) AppFonts.applyTo(shutterSpeedButton);
        }
        if (focusButton != null) {
            setLp(focusButton,
                    retro ? dp(flipShown ? 38 : 44) : -2,
                    dp(zoomRowHeightDp()));
        }
        if (flipButton != null) {
            setLp(flipButton, dp(retro ? 34 : 32),
                    dp(zoomRowHeightDp()));
            flipButton.setTextSize(retro ? 16 : 14);
            retintFlipButton();
        }
        // Deck.
        if (deckView != null) setLp(deckView, -1, dp(retro ? 78 : 68));
        if (previewWindow != null) {
            setLp(previewWindow, dp(retro ? 86 : 62), dp(retro ? 42 : 62));
        }
        if (shutterView != null) setLp(shutterView, 0, dp(retro ? 78 : 64));
        if (filmWindow != null) {
            setLp(filmWindow, dp(86), dp(retro ? 42 : 62));
        }
        // HUD + badge: retro HUD replaces the film badge.
        final int hudVis = retro ? View.VISIBLE : View.GONE;
        if (hudMm != null) hudMm.setVisibility(hudVis);
        if (hudCount != null) hudCount.setVisibility(hudVis);
        if (hudIso != null) hudIso.setVisibility(hudVis);
        if (hudSpeed != null) hudSpeed.setVisibility(hudVis);
        if (vfBadge != null) {
            vfBadge.setVisibility(retro ? View.GONE : View.VISIBLE);
        }
        for (TextView label : engravedLabels) {
            label.setTextColor(theme.retroEngraved());
            label.setShadowLayer(1f, 0f, 1f, 0x8CFFFFFF);
        }
        refreshRetroHud();
        // Tier overrides ride on top of the skin sizes, so a skin
        // toggle on a tall/short/wide window keeps its tier.
        applyAdaptiveLayout();
    }

    /** Ratio labels relative to the main lens ("0.6×", "1×", "2×",
     *  "3×") for the retro focal buttons; mm stays the sub-label. */
    private String[] zoomRatioLabels() {
        final String[] out = new String[zoomRatios.length];
        final float main = zoomMainRatio > 0f ? zoomMainRatio : 1f;
        for (int i = 0; i < zoomRatios.length; i++) {
            final float r = zoomRatios[i] / main;
            out[i] = (Math.abs(r - Math.round(r)) < 0.05f
                    ? String.valueOf(Math.round(r))
                    : String.format(java.util.Locale.US, "%.1f", r))
                    + "×";
        }
        return out;
    }

    /** Retro HUD + deck labels from real state. No-op off retro. */
    private void refreshRetroHud() {
        if (!retroLayout) return;
        final int sel = zoomSwitch != null ? zoomSwitch.getSelected() : -1;
        if (hudMm != null) {
            hudMm.setText(frontFacing ? "前置"
                    : sel >= 0 && sel < zoomLabels.length
                    ? zoomLabels[sel] : "");
        }
        final String film = realisticMode && currentRoll != null
                ? currentRoll.filmStock : selectedFilm;
        final FilmBoxArt.FilmInfo info = filmInfoFor(film);
        if (deckCountLabel != null) {
            final String label = info == null ? ""
                    : info.name.toUpperCase(java.util.Locale.US);
            deckCountLabel.setText(label);
            deckCountLabel.setTextSize(label.length() > 13 ? 7f
                    : label.length() > 10 ? 8f : 9f);
        }
        if (hudCount != null) {
            hudCount.setText(realisticMode && currentRoll != null
                    ? String.valueOf(currentRoll.currentCount) : "");
        }
        if (deckShutterLabel != null) {
            final boolean full = realisticMode && currentRoll != null
                    && FilmRollStore.STATUS_READY_TO_DEVELOP
                            .equals(currentRoll.status);
            deckShutterLabel.setText(full ? "满卷 · 去冲洗" : "快门");
        }
        if (hudIso != null) {
            hudIso.setText(lastMeteredIso > 0
                    ? "ISO " + lastMeteredIso : "ISO --");
        }
        if (hudSpeed != null) {
            final String speed = shutterSpeedText();
            hudSpeed.setText(lensAperture > 0f
                    ? speed + " · f/" + String.format(
                            java.util.Locale.US, "%.1f", lensAperture)
                    : speed);
        }
        final int wf = theme.retroWayfinding();
        for (TextView hud : new TextView[]{hudMm, hudCount, hudIso,
                hudSpeed}) {
            if (hud == null) continue;
            hud.setTypeface(android.graphics.Typeface.MONOSPACE,
                    android.graphics.Typeface.BOLD);
            hud.setTextColor(wf);
            hud.setShadowLayer(dp(4f), 0f, 0f, wf);
        }
    }

    private void retintPage() {
        theme = TactileTheme.load(this);
        if (rootView != null) {
            if (theme.console2001) {
                // The whole page is the beveled phone plate with
                // corner screws (prototype .phone).
                rootView.setBackground(retroDrawable(
                        Console2001Drawable.PLATE, 26f));
            } else {
                rootView.setBackgroundColor(theme.surface);
            }
        }
        applySystemBars();
        applyRetroLayout(theme.console2001);
        if (flashSlider != null) flashSlider.setTheme(theme);
        if (engineSwitch != null) engineSwitch.setTheme(theme);
        if (settingsButton != null) settingsButton.setTheme(theme);
        if (finderHousing != null) {
            final GradientDrawable housingBg = new GradientDrawable();
            housingBg.setColor(theme.surfaceContainer);
            housingBg.setCornerRadius(dp(22));
            if (theme.console2001) {
                // Carbon / brown bezel with corner screws, 14dp
                // radius and 7dp padding per the prototype.
                finderHousing.setBackground(new Console2001Drawable(
                        this, Console2001Drawable.CARBON, 14f, true,
                        Console2001Drawable.variantOf(theme)));
                finderHousing.setPadding(dp(7), dp(7), dp(7), dp(7));
            } else if (theme.panelPattern) {
                // Pop: halftone dots over the panel. The dots are a
                // print texture, so they sit above the solid panel
                // colour in a LayerDrawable; every other skin keeps
                // the plain GradientDrawable.
                finderHousing.setBackground(new LayerDrawable(
                        new Drawable[]{housingBg,
                                new HalftoneDotsDrawable(this, 0x1A000000,
                                        16f, 1.3f)}));
            } else {
                finderHousing.setBackground(housingBg);
            }
            if (!theme.console2001) {
                finderHousing.setPadding(dp(5), dp(5), dp(5), dp(5));
            }
            finderHousing.post(() -> layoutHousing());
        }
        if (evDial != null) evDial.setTheme(theme);
        if (evLabelView != null) {
            evLabelView.setTextColor(theme.onSurface);
            // Engraved label: indigo ink, white lower offset.
            if (theme.console2001) {
                evLabelView.setShadowLayer(1f, 0f, 1f, 0x8CFFFFFF);
            } else {
                evLabelView.setShadowLayer(0f, 0f, 0f, 0);
            }
        }
        if (evReadout != null) retintLedReadout(evReadout);
        retintViewfinderPill(vfBadge);
        retintViewfinderPill(statusPill);
        if (zoomSwitch != null) zoomSwitch.setTheme(theme);
        if (shutterSpeedButton != null) {
            shutterSpeedButton.setTextColor(theme.onSurface);
            if (theme.console2001) {
                shutterSpeedButton.setBackground(retroDrawable(
                        Console2001Drawable.METAL, 8f));
                shutterSpeedButton.setTextColor(theme.retroEngraved());
            } else {
                final GradientDrawable speedBg = new GradientDrawable();
                speedBg.setColor(theme.surfaceContainer);
                speedBg.setCornerRadius(dp(10));
                shutterSpeedButton.setBackground(speedBg);
            }
        }
        if (mfSlider != null) mfSlider.setTheme(theme);
        retintFlipButton();
        if (mfDistanceLabel != null) retintLedReadout(mfDistanceLabel);
        if (overlayView != null) overlayView.setTheme(theme);
        if (previewWindow != null) previewWindow.setTheme(theme);
        if (shutterView != null) shutterView.setTheme(theme);
        if (filmWindow != null) filmWindow.setTheme(theme);
        for (TextView step : new TextView[]{evMinusButton, evPlusButton}) {
            if (step == null) continue;
            step.setBackground(retroDrawable(
                    Console2001Drawable.METAL, 8f));
            step.setTextColor(theme.retroEngraved());
        }
        refreshRetroHud();
    }

    /** A numeric readout: on Console 2001 a carbon LED window with
     *  amber digits; on every other skin the plain variant-coloured
     *  text it always was (background and padding fully restored). */
    private void retintLedReadout(TextView tv) {
        if (theme.console2001) {
            tv.setBackground(retroDrawable(
                    Console2001Drawable.CARBON, 7f));
            tv.setTextColor(theme.retroWayfinding());
            tv.setPadding(dp(7), dp(2), dp(7), dp(2));
            tv.setShadowLayer(dp(4f), 0f, 0f,
                    theme.retroWayfinding());
        } else {
            tv.setBackground(null);
            tv.setTextColor(theme.onSurfaceVariant);
            tv.setPadding(0, 0, 0, 0);
            tv.setShadowLayer(0f, 0f, 0f, 0);
        }
    }

    /** A viewfinder pill (film badge / status): carbon + amber LED
     *  text on Console 2001, the fixed dark pill otherwise. */
    private void retintViewfinderPill(TextView pill) {
        if (pill == null) return;
        if (theme.console2001) {
            pill.setBackground(retroDrawable(
                    Console2001Drawable.CARBON, 6f));
            pill.setTextColor(theme.retroWayfinding());
            pill.setShadowLayer(dp(4f), 0f, 0f,
                    theme.retroWayfinding());
        } else {
            final GradientDrawable bg = new GradientDrawable();
            bg.setColor(0x9418181C);
            bg.setCornerRadius(dp(6));
            pill.setBackground(bg);
            pill.setTextColor(0xFFF4F4F6);
            pill.setShadowLayer(0f, 0f, 0f, 0);
        }
    }

    /** Tint the system bars to the theme surface and set the icon
     *  brightness to match the theme (dark icons on light, light icons
     *  on dark). */
    private void applySystemBars() {
        try {
            getWindow().setStatusBarColor(theme.surface);
            getWindow().setNavigationBarColor(theme.surface);
            final View decor = getWindow().getDecorView();
            int flags = decor.getSystemUiVisibility();
            if (theme.dark) {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            } else {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(flags);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // Settings bottom sheet (M3SheetView). Built fresh on every open so
    // the controls always match the stored settings and the caps.
    // ------------------------------------------------------------------

    private void showSettingsSheet() {
        if (settingsSheet == null) return;
        buildSettingsSheetContent();
        settingsSheet.show((android.view.ViewGroup) rootView);
    }

    private void buildSettingsSheetContent() {
        final android.widget.ScrollView scroll =
                new android.widget.ScrollView(this);
        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(14), dp(18), dp(26));
        scroll.addView(content,
                new android.widget.ScrollView.LayoutParams(-1, -2));

        // Header: title + subtitle + "完成" pill.
        final LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
        final TextView title = new TextView(this);
        title.setText("相机设置");
        title.setTextSize(16);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(theme.onSurface);
        titleCol.addView(title);
        final TextView sub = new TextView(this);
        sub.setText("取景辅助 · 拟真胶卷 · 皮肤 · 快门音效");
        sub.setTextSize(11);
        sub.setTextColor(theme.onSurfaceVariant);
        titleCol.addView(sub);
        header.addView(titleCol);
        final TextView done = tonalPill("完成");
        done.setOnClickListener(v -> settingsSheet.hide());
        header.addView(done);
        final LinearLayout.LayoutParams headerLp =
                new LinearLayout.LayoutParams(-1, -2);
        headerLp.bottomMargin = dp(12);
        content.addView(header, headerLp);

        // Toggle rows: grid / level / realistic / fast capture.
        gridSwitch = new M3SwitchView(this);
        gridSwitch.setTheme(theme);
        gridSwitch.setOnCheckedChangeListener(on ->
                CameraSettings.setGrid(this, on
                        ? CameraOverlayView.GRID_THIRDS
                        : CameraOverlayView.GRID_OFF));
        content.addView(settingRow("九宫格辅助线",
                "取景框显示三分构图参考线", gridSwitch));
        levelSwitch = new M3SwitchView(this);
        levelSwitch.setTheme(theme);
        levelSwitch.setOnCheckedChangeListener(on ->
                CameraSettings.setLevel(this, on));
        content.addView(settingRow("水平仪指示线",
                "显示地平线基准与横滚角度", levelSwitch));
        realisticSwitch = new M3SwitchView(this);
        realisticSwitch.setTheme(theme);
        realisticSwitch.setOnCheckedChangeListener(this::setRealistic);
        content.addView(settingRow("拟真胶卷模式（盲拍）",
                "隐藏实时成片预览，改为卷数计数与剪片", realisticSwitch));
        fastCaptureSwitch = new M3SwitchView(this);
        fastCaptureSwitch.setTheme(theme);
        fastCaptureSwitch.setOnCheckedChangeListener(this::setFastCapture);
        content.addView(settingRow("极速抓拍",
                "跳过快门动画，抓拍更快。", fastCaptureSwitch));
        // Phase 4 (weather-develop): the auto scene pick. Off by default;
        // when on, opening the camera applies the weather/time
        // recommendation once. A hand pick in that session wins.
        sceneAutoSwitch = new M3SwitchView(this);
        sceneAutoSwitch.setTheme(theme);
        sceneAutoSwitch.setOnCheckedChangeListener(on ->
                CameraSettings.setSceneAuto(this, on));
        content.addView(settingRow("自动场景选片",
                "打开相机时按当时天气与时段推荐胶片（手动换片后不再自动改）",
                sceneAutoSwitch));

        // Phase 5 (defects): three independent overlay switches, all
        // off by default, plus one shared intensity slider. The switches
        // write prefs at once; the render reads them at capture time.
        content.addView(sectionTitle("胶片瑕疵"));
        leakSwitch = new M3SwitchView(this);
        leakSwitch.setTheme(theme);
        leakSwitch.setOnCheckedChangeListener(on ->
                CameraSettings.setDefectLightLeak(this, on));
        content.addView(settingRow("随机漏光",
                "暖红/琥珀光斑与边缘漏光，片头片尾更重", leakSwitch));
        scratchSwitch = new M3SwitchView(this);
        scratchSwitch.setTheme(theme);
        scratchSwitch.setOnCheckedChangeListener(on ->
                CameraSettings.setDefectScratches(this, on));
        content.addView(settingRow("胶片划痕",
                "细微纵向划痕线，低对比度不遮主体", scratchSwitch));
        dustSwitch = new M3SwitchView(this);
        dustSwitch.setTheme(theme);
        dustSwitch.setOnCheckedChangeListener(on ->
                CameraSettings.setDefectDust(this, on));
        content.addView(settingRow("暗房微尘",
                "极小低透明度暗点/亮点", dustSwitch));
        defectIntensityLabel = new TextView(this);
        defectIntensityLabel.setTextSize(14);
        defectIntensityLabel.setTextColor(theme.onSurface);
        defectIntensitySeek = new android.widget.SeekBar(this);
        defectIntensitySeek.setMax(100);
        defectIntensitySeek.setOnSeekBarChangeListener(
                new android.widget.SeekBar.OnSeekBarChangeListener() {
                    @Override
                    public void onProgressChanged(
                            android.widget.SeekBar seekBar, int progress,
                            boolean fromUser) {
                        if (!fromUser) return;
                        CameraSettings.setDefectIntensity(
                                CameraActivity.this, progress);
                        syncDefectIntensityLabel(progress);
                    }

                    @Override
                    public void onStartTrackingTouch(
                            android.widget.SeekBar seekBar) {
                    }

                    @Override
                    public void onStopTrackingTouch(
                            android.widget.SeekBar seekBar) {
                    }
                });
        final LinearLayout intensityRow = new LinearLayout(this);
        intensityRow.setOrientation(LinearLayout.VERTICAL);
        intensityRow.setPadding(dp(12), dp(12), dp(12), dp(12));
        final android.graphics.drawable.GradientDrawable intensityBg =
                new android.graphics.drawable.GradientDrawable();
        intensityBg.setColor(theme.surfaceContainer);
        intensityBg.setCornerRadius(dp(16));
        intensityRow.setBackground(intensityBg);
        intensityRow.addView(defectIntensityLabel,
                new LinearLayout.LayoutParams(-1, -2));
        intensityRow.addView(defectIntensitySeek,
                new LinearLayout.LayoutParams(-1, -2));
        final LinearLayout.LayoutParams intensityLp =
                new LinearLayout.LayoutParams(-1, -2);
        intensityLp.bottomMargin = dp(8);
        content.addView(intensityRow, intensityLp);

        // Skins: a vertical list -- the built-ins (Haze / Forest /
        // Leica / Pop / 自定义) first, then any installed workshop
        // skins. Picking one re-themes the camera page at once
        // (applyTheme closes this sheet; the page behind is already in
        // the new skin). A list, not a segmented control: the list is
        // dynamic (workshop installs add rows) and a row can carry a
        // delete button, which a segmented control cannot.
        content.addView(sectionTitle("机身皮肤"));
        skinListContainer = new LinearLayout(this);
        skinListContainer.setOrientation(LinearLayout.VERTICAL);
        buildSkinList(skinListContainer);
        content.addView(skinListContainer);

        // "我的自定义" drawer: the saved custom slots, kept apart
        // from the built-in presets (see buildSlotList). The header
        // toggles the drawer; the rows live in slotListContainer.
        content.addView(customDrawerHeader());
        slotListContainer = new LinearLayout(this);
        slotListContainer.setOrientation(LinearLayout.VERTICAL);
        buildSlotList(slotListContainer);
        slotListContainer.setVisibility(
                slotExpanded ? View.VISIBLE : View.GONE);
        content.addView(slotListContainer);

        // Shutter pattern: six presets + "follow skin". Stored as a
        // user override; changing it re-tints the page at once (the
        // shutter button is on the page, the sheet stays open).
        content.addView(sectionTitle("快门图案"));
        shutterPatternContainer = new LinearLayout(this);
        shutterPatternContainer.setOrientation(LinearLayout.VERTICAL);
        buildShutterPatternRows(shutterPatternContainer);
        content.addView(shutterPatternContainer);

        // Creative workshop: import a skin file. The picker hands back
        // a JSON file; it is validated and installed by
        // onActivityResult, never by this row.
        content.addView(sectionTitle("创意工坊"));
        content.addView(settingRow("从文件导入外观",
                "提交 .spektra-skin.json，自动安装为新皮肤", importPill()));
        final TextView workshopNote = new TextView(this);
        workshopNote.setText("外观文件只保存在本机，不联网。已安装的外观"
                + "在皮肤列表里可以删除；删掉正在用的外观会回到 Haze。");
        workshopNote.setTextSize(12);
        workshopNote.setTextColor(theme.onSurfaceVariant);
        final LinearLayout.LayoutParams noteLp =
                new LinearLayout.LayoutParams(-1, -2);
        noteLp.topMargin = dp(2);
        noteLp.bottomMargin = dp(8);
        content.addView(workshopNote, noteLp);

        // Mechanical shutter sound: on/off + timbre. The three sounds
        // are CC0 (see docs/SHUTTER_SOUNDS.md); picking a timbre plays
        // it once as a preview.
        content.addView(sectionTitle("快门音效"));
        soundSwitch = new M3SwitchView(this);
        soundSwitch.setTheme(theme);
        soundSwitch.setOnCheckedChangeListener(on -> {
            CameraSettings.setShutterSound(this, on);
            syncSettingsSheet();
        });
        content.addView(settingRow("机械快门音效",
                "按下快门时播放机械快门声（跟随媒体音量）", soundSwitch));
        timbreSegmented = new M3SegmentedView(this);
        timbreSegmented.setTheme(theme);
        timbreSegmented.setLabels(CameraSettings.SHUTTER_TIMBRE_LABELS);
        timbreSegmented.setOnSelectedListener(i -> setShutterTimbre(i));
        final LinearLayout.LayoutParams timbreLp =
                new LinearLayout.LayoutParams(-1, dp(40));
        timbreLp.bottomMargin = dp(4);
        content.addView(timbreSegmented, timbreLp);

        // Pro controls: metering + WB + shutter + ISO.
        content.addView(sectionTitle("专业控制"));
        if (canMeterRegions) {
            meteringSegmented = new M3SegmentedView(this);
            meteringSegmented.setTheme(theme);
            meteringSegmented.setLabels(
                    new String[]{"矩阵", "中央重点", "点"});
            meteringSegmented.setOnSelectedListener(i -> setMetering(i));
            content.addView(meteringSegmented,
                    new LinearLayout.LayoutParams(-1, dp(40)));
        }
        wbChipRow = chipSection(content, "白平衡");
        shutterChipRow = chipSection(content, "快门");
        isoChipRow = chipSection(content, "ISO");
        // Capped auto exposure: the highest ISO the auto strategy
        // may use in the dark (see cappedAutoExposure). Below the
        // cap the strategy slows the shutter to 1/4 s instead of
        // raising the ISO; past the cap it accepts a dark frame.
        maxIsoChipRow = chipSection(content, "最高 ISO");

        // Close camera.
        final TextView closeCamera = tonalPill("关闭相机");
        closeCamera.setGravity(Gravity.CENTER);
        closeCamera.setPadding(0, dp(10), 0, dp(10));
        closeCamera.setOnClickListener(v -> finish());
        final LinearLayout.LayoutParams closeLp =
                new LinearLayout.LayoutParams(-1, -2);
        closeLp.topMargin = dp(16);
        content.addView(closeCamera, closeLp);

        AppFonts.applyTo(scroll);
        settingsSheet.setContent(scroll);
        settingsBuilt = true;
        rebuildSettingsChips();
        syncSettingsSheet();
    }

    /** One settings row: title + description on the left, a control on
     *  the right. Surface container background, 16dp radius. */
    private LinearLayout settingRow(String title, String desc, View control) {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(12), dp(12), dp(12));
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.surfaceContainer);
        bg.setCornerRadius(dp(16));
        row.setBackground(bg);
        final LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f));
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
        row.addView(control);
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        return row;
    }

    /** A labelled chip row inside the settings sheet: the label plus a
     *  horizontally scrolling row of chips. Returns the chip row. */
    private LinearLayout chipSection(LinearLayout parent, String label) {
        final TextView title = new TextView(this);
        title.setText(label);
        title.setTextSize(13);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(theme.onSurfaceVariant);
        final LinearLayout.LayoutParams titleLp =
                new LinearLayout.LayoutParams(-2, -2);
        titleLp.topMargin = dp(12);
        titleLp.bottomMargin = dp(6);
        parent.addView(title, titleLp);
        final HorizontalScrollView scroller = new HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        scroller.addView(row,
                new HorizontalScrollView.LayoutParams(-2, -2));
        parent.addView(scroller,
                new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    /** Bring the open settings sheet in line with the stored settings.
     *  No-op until the sheet is built. */
    private void syncSettingsSheet() {
        if (!settingsBuilt) return;
        if (gridSwitch != null) {
            gridSwitch.setChecked(CameraSettings.getGrid(this)
                    != CameraOverlayView.GRID_OFF, false);
        }
        if (levelSwitch != null) {
            levelSwitch.setChecked(CameraSettings.getLevel(this), false);
        }
        if (realisticSwitch != null) {
            realisticSwitch.setChecked(realisticMode, false);
        }
        if (fastCaptureSwitch != null) {
            fastCaptureSwitch.setChecked(
                    CameraSettings.getFastCapture(this), false);
        }
        if (sceneAutoSwitch != null) {
            sceneAutoSwitch.setChecked(
                    CameraSettings.isSceneAuto(this), false);
        }
        if (leakSwitch != null) {
            leakSwitch.setChecked(
                    CameraSettings.isDefectLightLeak(this), false);
        }
        if (scratchSwitch != null) {
            scratchSwitch.setChecked(
                    CameraSettings.isDefectScratches(this), false);
        }
        if (dustSwitch != null) {
            dustSwitch.setChecked(
                    CameraSettings.isDefectDust(this), false);
        }
        final int defectIntensity = CameraSettings.getDefectIntensity(this);
        if (defectIntensitySeek != null) {
            defectIntensitySeek.setProgress(defectIntensity);
        }
        syncDefectIntensityLabel(defectIntensity);
        if (soundSwitch != null) {
            soundSwitch.setChecked(
                    CameraSettings.getShutterSound(this), false);
        }
        if (skinListContainer != null) {
            buildSkinList(skinListContainer);
        }
        if (slotListContainer != null) {
            buildSlotList(slotListContainer);
        }
        if (shutterPatternContainer != null) {
            buildShutterPatternRows(shutterPatternContainer);
        }
        final boolean soundOn = CameraSettings.getShutterSound(this);
        if (timbreSegmented != null) {
            timbreSegmented.setSelected(
                    CameraSettings.getShutterTimbre(this));
            timbreSegmented.setEnabled(soundOn);
            timbreSegmented.setAlpha(soundOn ? 1f : 0.45f);
        }
        if (meteringSegmented != null) {
            meteringSegmented.setSelected(CameraSettings.getMetering(this));
        }
        final String sig = chipCapsSignature();
        if (!sig.equals(chipCapsSignature)) rebuildSettingsChips();
        syncChipRow(wbChipRow, CameraSettings.getWb(this));
        syncChipRow(shutterChipRow, CameraSettings.getShutterNs(this));
        syncChipRow(isoChipRow, CameraSettings.getIso(this));
        // The effective cap, not the stored one: on a sensor that
        // tops out below the stored value the row shows the cap that
        // actually applies (see effectiveMaxIso).
        syncChipRow(maxIsoChipRow, effectiveMaxIso());
    }

    /** Phase 5 (defects): the intensity label above the slider. */
    private void syncDefectIntensityLabel(int intensity) {
        if (defectIntensityLabel != null) {
            defectIntensityLabel.setText("瑕疵强度 · " + intensity + "%");
        }
    }

    // ---- Skins: list, custom palette, workshop import ----

    /** Rebuilds the skin list rows: the built-ins, then the
     *  installed workshop skins (name order). The selected row is
     *  highlighted; workshop rows carry a delete button. */
    private void buildSkinList(LinearLayout parent) {
        parent.removeAllViews();
        final String current = TactileTheme.getSkin(this);
        final String[] ids = TactileTheme.allSkinIds(this);
        final String[] labels = TactileTheme.allSkinLabels(this);
        for (int i = 0; i < ids.length; i++) {
            final String id = ids[i];
            parent.addView(skinRow(id, labels[i], id.equals(current),
                    !TactileTheme.isBuiltin(id)));
        }
    }

    private LinearLayout skinRow(final String id, final String label,
            boolean selected, boolean workshop) {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(selected ? theme.primaryContainer
                : theme.surfaceContainer);
        bg.setCornerRadius(dp(16));
        row.setBackground(bg);
        final TactileTheme skinTheme = TactileTheme.forSkin(this, id);
        row.addView(skinSwatch(new int[]{skinTheme.surface,
                skinTheme.panelActive, skinTheme.accent}));
        final TextView labelView = new TextView(this);
        labelView.setText(label);
        labelView.setTextSize(14);
        if (selected) {
            labelView.setTypeface(
                    android.graphics.Typeface.DEFAULT_BOLD);
        }
        labelView.setTextColor(selected ? theme.onPrimaryContainer
                : theme.onSurface);
        final LinearLayout.LayoutParams labelLp =
                new LinearLayout.LayoutParams(0,
                        LayoutParams.WRAP_CONTENT, 1f);
        labelView.setLayoutParams(labelLp);
        row.addView(labelView);
        if (selected) {
            final TextView check = new TextView(this);
            check.setText("✓");
            check.setTextSize(16);
            check.setTextColor(theme.onPrimaryContainer);
            check.setPadding(dp(4), 0, dp(4), 0);
            row.addView(check);
        }
        if (workshop) {
            final TextView del = new TextView(this);
            del.setText("删除");
            del.setTextSize(12);
            del.setTextColor(theme.error);
            del.setPadding(dp(8), dp(4), dp(8), dp(4));
            del.setOnClickListener(v -> confirmDeleteSkin(id, label));
            row.addView(del);
        }
        row.setOnClickListener(v -> {
            TactileTheme.setSkin(this, id);
            buzz(15);
            applyTheme();
        });
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(6);
        row.setLayoutParams(lp);
        return row;
    }

    /** Three small colour dots (chassis / switch / accent) as a skin's
     *  swatch. */
    private LinearLayout skinSwatch(int[] colors) {
        final LinearLayout sw = new LinearLayout(this);
        sw.setOrientation(LinearLayout.HORIZONTAL);
        for (int c : colors) {
            final View dot = new View(this);
            final GradientDrawable bg = new GradientDrawable();
            bg.setColor(c);
            bg.setShape(GradientDrawable.OVAL);
            dot.setBackground(bg);
            final LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(dp(10), dp(10));
            lp.rightMargin = dp(4);
            dot.setLayoutParams(lp);
            sw.addView(dot);
        }
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = dp(10);
        sw.setLayoutParams(lp);
        return sw;
    }

    /** Deletes an installed workshop skin (confirm first). If the skin
     *  in use is deleted, the camera falls back to Haze. */
    private void confirmDeleteSkin(final String id, final String label) {
        new AlertDialog.Builder(this)
                .setTitle("删除外观")
                .setMessage("删除「" + label + "」吗？已安装的文件会被移除。")
                .setPositiveButton("删除", (d, w) -> {
                    final boolean wasCurrent =
                            id.equals(TactileTheme.getSkin(this));
                    WorkshopSkinStore.delete(this, id);
                    if (wasCurrent) {
                        TactileTheme.setSkin(this, TactileTheme.SKIN_HAZE);
                        applyTheme();
                    } else if (skinListContainer != null) {
                        buildSkinList(skinListContainer);
                    }
                    Toast.makeText(getApplicationContext(),
                            "已删除「" + label + "」", Toast.LENGTH_SHORT)
                            .show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---- Custom slots ("我的自定义" drawer) ----

    /** The drawer header: title + expand/collapse chevron. Tapping
     *  it toggles the drawer (default expanded). */
    private LinearLayout customDrawerHeader() {
        final LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = new TextView(this);
        title.setText("我的自定义");
        title.setTextSize(13);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(theme.onSurfaceVariant);
        final LinearLayout.LayoutParams titleLp =
                new LinearLayout.LayoutParams(0,
                        LayoutParams.WRAP_CONTENT, 1f);
        title.setLayoutParams(titleLp);
        header.addView(title);
        final TextView chevron = new TextView(this);
        chevron.setText(slotExpanded ? "▾" : "▸");
        chevron.setTextSize(14);
        chevron.setTextColor(theme.onSurfaceVariant);
        header.addView(chevron);
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(16);
        lp.bottomMargin = dp(8);
        header.setLayoutParams(lp);
        header.setOnClickListener(v -> {
            slotExpanded = !slotExpanded;
            chevron.setText(slotExpanded ? "▾" : "▸");
            if (slotListContainer != null) {
                slotListContainer.setVisibility(
                        slotExpanded ? View.VISIBLE : View.GONE);
            }
        });
        return header;
    }

    /** Rebuilds the drawer rows: one row per saved slot (name + four
     *  colour dots + selected state), then the "新建自定义" row.
     *  The current slot's row is highlighted; when a built-in or
     *  workshop skin is in use, no slot row is highlighted (and no
     *  main-list row is, either, for a slot). */
    private void buildSlotList(LinearLayout parent) {
        parent.removeAllViews();
        final java.util.List<CustomSlots.Slot> slots =
                CustomSlots.list(this);
        final String current = TactileTheme.getSkin(this);
        // The slot in use: "custom:<id>" names it directly; a bare
        // stored "custom" (pre-slots) resolves to the first slot.
        final String currentSlotId;
        if (current != null && current.startsWith("custom:")) {
            currentSlotId = current.substring(7);
        } else if (TactileTheme.SKIN_CUSTOM.equals(current)
                && !slots.isEmpty()) {
            currentSlotId = slots.get(0).id;
        } else {
            currentSlotId = null;
        }
        if (slots.isEmpty()) {
            final TextView empty = new TextView(this);
            empty.setText("还没有自定义，点新建做一个");
            empty.setTextSize(12);
            empty.setTextColor(theme.onSurfaceVariant);
            final LinearLayout.LayoutParams emptyLp =
                    new LinearLayout.LayoutParams(-1, -2);
            emptyLp.bottomMargin = dp(6);
            empty.setLayoutParams(emptyLp);
            parent.addView(empty);
        }
        for (CustomSlots.Slot s : slots) {
            parent.addView(slotRow(s, s.id.equals(currentSlotId)));
        }
        parent.addView(newSlotRow());
    }

    private LinearLayout slotRow(final CustomSlots.Slot slot,
            boolean selected) {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(selected ? theme.primaryContainer
                : theme.surfaceContainer);
        bg.setCornerRadius(dp(16));
        row.setBackground(bg);
        // The four colour dots: tapping them opens the colour editor
        // (a child click consumes the touch, so the row's own
        // switch-on-tap does not fire).
        final LinearLayout dots = skinSwatch(new int[]{
                slot.panelActive, slot.chassis,
                slot.frameLine, slot.levelLine});
        dots.setOnClickListener(v -> showSlotEditor(slot.id));
        row.addView(dots);
        final TextView labelView = new TextView(this);
        labelView.setText(slot.name);
        labelView.setTextSize(14);
        if (selected) {
            labelView.setTypeface(
                    android.graphics.Typeface.DEFAULT_BOLD);
        }
        labelView.setTextColor(selected ? theme.onPrimaryContainer
                : theme.onSurface);
        final LinearLayout.LayoutParams labelLp =
                new LinearLayout.LayoutParams(0,
                        LayoutParams.WRAP_CONTENT, 1f);
        labelView.setLayoutParams(labelLp);
        row.addView(labelView);
        if (selected) {
            final TextView check = new TextView(this);
            check.setText("✓");
            check.setTextSize(16);
            check.setTextColor(theme.onPrimaryContainer);
            check.setPadding(dp(4), 0, dp(4), 0);
            row.addView(check);
        }
        final TextView edit = new TextView(this);
        edit.setText("编辑");
        edit.setTextSize(12);
        edit.setTextColor(theme.onSurfaceVariant);
        edit.setPadding(dp(8), dp(4), dp(8), dp(4));
        edit.setOnClickListener(v -> showSlotEditor(slot.id));
        row.addView(edit);
        final TextView del = new TextView(this);
        del.setText("删除");
        del.setTextSize(12);
        del.setTextColor(theme.error);
        del.setPadding(dp(8), dp(4), dp(8), dp(4));
        del.setOnClickListener(v -> deleteSlot(slot.id, slot.name));
        row.addView(del);
        row.setOnClickListener(v -> {
            TactileTheme.setSkin(this, "custom:" + slot.id);
            buzz(15);
            applyTheme();
        });
        row.setOnLongClickListener(v -> {
            renameSlotDialog(slot);
            return true;
        });
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(6);
        row.setLayoutParams(lp);
        return row;
    }

    /** The "新建自定义" row at the bottom of the drawer, with the
     *  used / max count. */
    private LinearLayout newSlotRow() {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.surfaceContainer);
        bg.setCornerRadius(dp(16));
        row.setBackground(bg);
        final TextView plus = new TextView(this);
        plus.setText("+");
        plus.setTextSize(16);
        plus.setTextColor(theme.onSurfaceVariant);
        plus.setPadding(0, 0, dp(8), 0);
        row.addView(plus);
        final TextView labelView = new TextView(this);
        labelView.setText("新建自定义");
        labelView.setTextSize(14);
        labelView.setTextColor(theme.onSurface);
        final LinearLayout.LayoutParams labelLp =
                new LinearLayout.LayoutParams(0,
                        LayoutParams.WRAP_CONTENT, 1f);
        labelView.setLayoutParams(labelLp);
        row.addView(labelView);
        final TextView count = new TextView(this);
        count.setText(CustomSlots.list(this).size() + " / "
                + CustomSlots.MAX_SLOTS);
        count.setTextSize(12);
        count.setTextColor(theme.onSurfaceVariant);
        row.addView(count);
        row.setOnClickListener(v -> {
            if (CustomSlots.list(this).size() >= CustomSlots.MAX_SLOTS) {
                Toast.makeText(getApplicationContext(),
                        "自定义已满 8 个，先删一个再建",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            showSlotEditor(null);
        });
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(6);
        row.setLayoutParams(lp);
        return row;
    }

    /** Opens the slot editor sheet: four colour rows for a new slot
     *  (starting from the current skin's colours) or an existing
     *  slot (its stored colours). "完成" saves the slot; "取消"
     *  discards the working copy. */
    private void showSlotEditor(final String slotId) {
        final CustomSlots.Slot slot = slotId == null ? null
                : CustomSlots.get(this, slotId);
        if (slotId != null && slot == null) return;
        slotEditorId = slotId;
        if (slot != null) {
            slotEditorColors = slot.colors();
        } else {
            slotEditorColors = new int[]{theme.panelActive, theme.surface,
                    theme.frameLine, theme.levelLine};
        }
        if (slotEditorSheet == null) {
            slotEditorSheet = new M3SheetView(this);
        }
        slotEditorSheet.setTheme(theme);
        final ScrollView scroll = new ScrollView(this);
        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(14), dp(18), dp(26));

        final LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = new TextView(this);
        title.setText(slot == null ? "新建自定义"
                : "编辑「" + slot.name + "」");
        title.setTextSize(16);
        title.setTextColor(theme.onSurface);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        final LinearLayout.LayoutParams titleLp =
                new LinearLayout.LayoutParams(0,
                        LayoutParams.WRAP_CONTENT, 1f);
        title.setLayoutParams(titleLp);
        header.addView(title);
        final TextView cancel = tonalPill("取消");
        cancel.setOnClickListener(v -> slotEditorSheet.hide());
        header.addView(cancel);
        final TextView done = tonalPill("完成");
        done.setOnClickListener(v -> saveSlotEditor());
        header.addView(done);
        content.addView(header);

        slotEditorRowsContainer = new LinearLayout(this);
        slotEditorRowsContainer.setOrientation(LinearLayout.VERTICAL);
        buildSlotEditorRows(slotEditorRowsContainer);
        final LinearLayout.LayoutParams rowsLp =
                new LinearLayout.LayoutParams(-1, -2);
        rowsLp.topMargin = dp(14);
        slotEditorRowsContainer.setLayoutParams(rowsLp);
        content.addView(slotEditorRowsContainer);

        final TextView note = new TextView(this);
        note.setText("点一行改一个颜色，四个颜色改完点“完成”保存。"
                + "深机身会自动配浅色文字，不用另外调。");
        note.setTextSize(12);
        note.setTextColor(theme.onSurfaceVariant);
        final LinearLayout.LayoutParams noteLp =
                new LinearLayout.LayoutParams(-1, -2);
        noteLp.topMargin = dp(12);
        content.addView(note, noteLp);

        scroll.addView(content);
        AppFonts.applyTo(scroll);
        slotEditorSheet.setContent(scroll);
        slotEditorSheet.show((android.view.ViewGroup) rootView);
    }

    /** Rebuilds the four colour rows in the slot editor (one per
     *  adjustable colour, bound to the working copy). */
    private void buildSlotEditorRows(LinearLayout parent) {
        parent.removeAllViews();
        for (int i = 0; i < TactileTheme.CUSTOM_TITLES.length; i++) {
            parent.addView(slotColorRow(i));
        }
    }

    private LinearLayout slotColorRow(final int index) {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.surfaceContainer);
        bg.setCornerRadius(dp(16));
        row.setBackground(bg);
        final TextView labelView = new TextView(this);
        labelView.setText(TactileTheme.CUSTOM_TITLES[index]);
        labelView.setTextSize(14);
        labelView.setTextColor(theme.onSurface);
        final LinearLayout.LayoutParams labelLp =
                new LinearLayout.LayoutParams(0,
                        LayoutParams.WRAP_CONTENT, 1f);
        labelView.setLayoutParams(labelLp);
        row.addView(labelView);
        final View swatch = new View(this);
        final GradientDrawable swBg = new GradientDrawable();
        swBg.setColor(slotEditorColors[index]);
        swBg.setCornerRadius(dp(6));
        swatch.setBackground(swBg);
        final LinearLayout.LayoutParams swLp =
                new LinearLayout.LayoutParams(dp(28), dp(28));
        swLp.rightMargin = dp(10);
        swatch.setLayoutParams(swLp);
        row.addView(swatch);
        final TextView hexView = new TextView(this);
        hexView.setText(toHex(slotEditorColors[index]));
        hexView.setTextSize(13);
        hexView.setTextColor(theme.onSurfaceVariant);
        row.addView(hexView);
        row.setOnClickListener(v -> {
            colorPickerForSlot = true;
            showColorPicker(index);
        });
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(6);
        row.setLayoutParams(lp);
        return row;
    }

    /** Saves the slot editor's working copy. A new slot gets the
     *  next auto-name and becomes the current skin; editing a slot
     *  keeps its name and re-tints the page at once when it is in
     *  use (the settings sheet stays open). */
    private void saveSlotEditor() {
        if (slotEditorColors == null) return;
        final int[] colors = slotEditorColors.clone();
        if (slotEditorId == null) {
            if (CustomSlots.list(this).size() >= CustomSlots.MAX_SLOTS) {
                Toast.makeText(getApplicationContext(),
                        "自定义已满 8 个，先删一个再建",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            final String id = CustomSlots.createSlot(this, colors);
            if (id == null) {
                Toast.makeText(getApplicationContext(),
                        "自定义已满 8 个，先删一个再建",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            slotEditorSheet.hide();
            final CustomSlots.Slot slot = CustomSlots.get(this, id);
            TactileTheme.setSkin(this, "custom:" + id);
            buzz(15);
            applyTheme();
            Toast.makeText(getApplicationContext(),
                    "已保存「" + (slot == null ? "自定义" : slot.name)
                            + "」，正在使用", Toast.LENGTH_SHORT).show();
            return;
        }
        final String id = slotEditorId;
        if (!CustomSlots.updateSlot(this, id, null, colors)) {
            slotEditorSheet.hide();
            return;
        }
        slotEditorSheet.hide();
        if (slotListContainer != null) {
            buildSlotList(slotListContainer);
        }
        if (("custom:" + id).equals(TactileTheme.getSkin(this))) {
            retintPage();
            syncAllControls();
        }
    }

    /** Rename a slot (long-press its row). An empty name leaves the
     *  old name in place. */
    private void renameSlotDialog(final CustomSlots.Slot slot) {
        final EditText input = new EditText(this);
        input.setText(slot.name);
        input.setSingleLine(true);
        input.setTextColor(theme.onSurface);
        input.setHintTextColor(theme.onSurfaceVariant);
        input.setPadding(dp(16), dp(8), dp(16), dp(8));
        new AlertDialog.Builder(this)
                .setTitle("重命名")
                .setView(input)
                .setPositiveButton("确定", (d, w) -> {
                    final String name = input.getText() == null ? ""
                            : input.getText().toString().trim();
                    if (name.isEmpty()) return;
                    if (CustomSlots.updateSlot(this, slot.id, name, null)
                            && slotListContainer != null) {
                        buildSlotList(slotListContainer);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** Delete a slot. Deleting the slot in use falls back to Haze
     *  (like the workshop delete) so no stored skin can point at a
     *  slot that no longer exists. No confirmation dialog. */
    private void deleteSlot(final String id, final String name) {
        final boolean wasCurrent =
                ("custom:" + id).equals(TactileTheme.getSkin(this));
        CustomSlots.deleteSlot(this, id);
        if (wasCurrent) {
            TactileTheme.setSkin(this, TactileTheme.SKIN_HAZE);
            applyTheme();
        } else if (slotListContainer != null) {
            buildSlotList(slotListContainer);
        }
        Toast.makeText(getApplicationContext(),
                "已删除「" + name + "」", Toast.LENGTH_SHORT).show();
    }

    // ---- Shutter patterns ----

    /** Rebuilds the shutter-pattern rows: the six patterns, then
     *  "跟随皮肤" (selected when no override is stored; it names
     *  the current skin's default pattern). */
    private void buildShutterPatternRows(LinearLayout parent) {
        parent.removeAllViews();
        final String override =
                TactileTheme.getShutterPatternOverride(this);
        for (int i = 0; i < TactileTheme.SHUTTER_PATTERNS.length; i++) {
            final String id = TactileTheme.SHUTTER_PATTERNS[i];
            parent.addView(shutterPatternRow(id,
                    TactileTheme.SHUTTER_PATTERN_LABELS[i],
                    id.equals(override)));
        }
        parent.addView(shutterPatternRow(null,
                "跟随皮肤（"
                        + TactileTheme.shutterPatternLabel(
                                theme.shutterPattern) + "）",
                override == null));
    }

    private LinearLayout shutterPatternRow(final String id,
            String label, boolean selected) {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(selected ? theme.primaryContainer
                : theme.surfaceContainer);
        bg.setCornerRadius(dp(16));
        row.setBackground(bg);
        final TextView labelView = new TextView(this);
        labelView.setText(label);
        labelView.setTextSize(14);
        if (selected) {
            labelView.setTypeface(
                    android.graphics.Typeface.DEFAULT_BOLD);
        }
        labelView.setTextColor(selected ? theme.onPrimaryContainer
                : theme.onSurface);
        final LinearLayout.LayoutParams labelLp =
                new LinearLayout.LayoutParams(0,
                        LayoutParams.WRAP_CONTENT, 1f);
        labelView.setLayoutParams(labelLp);
        row.addView(labelView);
        if (selected) {
            final TextView check = new TextView(this);
            check.setText("✓");
            check.setTextSize(16);
            check.setTextColor(theme.onPrimaryContainer);
            check.setPadding(dp(4), 0, dp(4), 0);
            row.addView(check);
        }
        row.setOnClickListener(v -> {
            TactileTheme.setShutterPatternOverride(this, id);
            buzz(15);
            retintPage();
            if (shutterPatternContainer != null) {
                buildShutterPatternRows(shutterPatternContainer);
            }
        });
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(6);
        row.setLayoutParams(lp);
        return row;
    }

    /** Opens the colour picker sheet for one colour: an HSV
     *  board (hue bar + saturation/value square) and a hex input. The
     *  picker live-updates the preview; "完成" saves the colour --
     *  into the slot editor's working copy when it was opened from
     *  there (colorPickerForSlot), otherwise into the legacy single
     *  custom colour. */
    private void showColorPicker(final int index) {
        colorPickerIndex = index;
        final int current = colorPickerForSlot && slotEditorColors != null
                ? slotEditorColors[index]
                : TactileTheme.getCustomColor(this, index);
        if (colorPickerSheet == null) {
            colorPickerSheet = new M3SheetView(this);
        }
        colorPickerSheet.setTheme(theme);
        final ScrollView scroll = new ScrollView(this);
        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(14), dp(18), dp(26));

        final LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = new TextView(this);
        title.setText(TactileTheme.CUSTOM_TITLES[index]);
        title.setTextSize(16);
        title.setTextColor(theme.onSurface);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        final LinearLayout.LayoutParams titleLp =
                new LinearLayout.LayoutParams(0,
                        LayoutParams.WRAP_CONTENT, 1f);
        title.setLayoutParams(titleLp);
        header.addView(title);
        final TextView done = tonalPill("完成");
        done.setOnClickListener(v -> {
            final int color = colorPickerView.getColor();
            colorPickerSheet.hide();
            if (colorPickerForSlot) {
                // Slot editor: write into the working copy and
                // rebuild the editor rows. Nothing is saved yet --
                // the editor's own "完成" saves the slot (and
                // re-tints when the edited slot is in use).
                if (slotEditorColors != null) {
                    slotEditorColors[colorPickerIndex] = color;
                }
                if (slotEditorRowsContainer != null) {
                    buildSlotEditorRows(slotEditorRowsContainer);
                }
                return;
            }
            TactileTheme.setCustomColor(this, colorPickerIndex, color);
            // If the custom skin is in use, the new colour shows on
            // the camera page at once (retint only -- the settings
            // sheet stays open for the next colour).
            if (TactileTheme.SKIN_CUSTOM.equals(
                    TactileTheme.getSkin(this))) {
                retintPage();
                syncAllControls();
            }
        });
        header.addView(done);
        content.addView(header);

        // Preview swatch + hex readout (live while dragging).
        final LinearLayout previewRow = new LinearLayout(this);
        previewRow.setOrientation(LinearLayout.HORIZONTAL);
        previewRow.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout.LayoutParams previewLp =
                new LinearLayout.LayoutParams(-1, -2);
        previewLp.topMargin = dp(14);
        previewLp.bottomMargin = dp(10);
        previewRow.setLayoutParams(previewLp);
        final View preview = new View(this);
        colorPickerPreviewBg = new GradientDrawable();
        colorPickerPreviewBg.setColor(current);
        colorPickerPreviewBg.setCornerRadius(dp(8));
        preview.setBackground(colorPickerPreviewBg);
        final LinearLayout.LayoutParams pvLp =
                new LinearLayout.LayoutParams(dp(40), dp(40));
        pvLp.rightMargin = dp(12);
        preview.setLayoutParams(pvLp);
        previewRow.addView(preview);
        final TextView hexReadout = new TextView(this);
        hexReadout.setText(toHex(current));
        hexReadout.setTextSize(15);
        hexReadout.setTextColor(theme.onSurface);
        previewRow.addView(hexReadout);
        content.addView(previewRow);

        colorPickerView = new HsvColorPickerView(this);
        colorPickerView.setColor(current);
        colorPickerView.setOnColorChangedListener(color -> {
            colorPickerPreviewBg.setColor(color);
            hexReadout.setText(toHex(color));
            if (colorPickerHex != null) {
                colorPickerHex.setText(toHex(color));
            }
        });
        content.addView(colorPickerView,
                new LinearLayout.LayoutParams(-1, -2));

        // Hex input: type #RRGGBB (or #AARRGGBB) and tap 应用.
        final LinearLayout hexRow = new LinearLayout(this);
        hexRow.setOrientation(LinearLayout.HORIZONTAL);
        hexRow.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout.LayoutParams hexRowLp =
                new LinearLayout.LayoutParams(-1, -2);
        hexRowLp.topMargin = dp(14);
        hexRow.setLayoutParams(hexRowLp);
        colorPickerHex = new EditText(this);
        colorPickerHex.setHint("#RRGGBB");
        colorPickerHex.setText(toHex(current));
        colorPickerHex.setTextSize(14);
        colorPickerHex.setTextColor(theme.onSurface);
        colorPickerHex.setHintTextColor(theme.onSurfaceVariant);
        colorPickerHex.setSingleLine(true);
        colorPickerHex.setInputType(
                android.text.InputType.TYPE_CLASS_TEXT);
        final LinearLayout.LayoutParams hexLp =
                new LinearLayout.LayoutParams(0,
                        LayoutParams.WRAP_CONTENT, 1f);
        hexLp.rightMargin = dp(10);
        colorPickerHex.setLayoutParams(hexLp);
        hexRow.addView(colorPickerHex);
        final TextView apply = tonalPill("应用");
        apply.setOnClickListener(v -> {
            final String text = colorPickerHex.getText() == null ? ""
                    : colorPickerHex.getText().toString().trim();
            final Integer parsed = parseHexColor(text);
            if (parsed == null) {
                Toast.makeText(getApplicationContext(),
                        "颜色格式不对，用 #RRGGBB（例如 #E30613）",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            colorPickerView.setColor(parsed);
            colorPickerPreviewBg.setColor(parsed);
            hexReadout.setText(toHex(parsed));
        });
        hexRow.addView(apply);
        content.addView(hexRow);

        final TextView note = new TextView(this);
        note.setText("拖动色板取色，或直接输入十六进制颜色。点“完成”保存。");
        note.setTextSize(12);
        note.setTextColor(theme.onSurfaceVariant);
        final LinearLayout.LayoutParams noteLp =
                new LinearLayout.LayoutParams(-1, -2);
        noteLp.topMargin = dp(12);
        content.addView(note, noteLp);

        scroll.addView(content);
        colorPickerSheet.setContent(scroll);
        colorPickerSheet.show((android.view.ViewGroup) rootView);
    }

    /** The workshop import pill ("选择文件") in the settings sheet. */
    private TextView importPill() {
        final TextView pill = tonalPill("选择文件");
        pill.setOnClickListener(v -> launchSkinImport());
        return pill;
    }

    /** Opens the system file picker for a workshop skin file
     *  (ACTION_OPEN_DOCUMENT, application/json). No new permission:
     *  the picker grants one-off read access to the chosen file. */
    private void launchSkinImport() {
        final Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        try {
            startActivityForResult(intent, REQUEST_IMPORT_SKIN);
        } catch (Throwable t) {
            Toast.makeText(getApplicationContext(),
                    "本机没有可用的文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode,
            Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_IMPORT_SKIN) return;
        if (resultCode != RESULT_OK || data == null
                || data.getData() == null) {
            return;
        }
        final Uri uri = data.getData();
        final String text;
        try {
            final ByteArrayOutputStream out =
                    new ByteArrayOutputStream();
            try (InputStream in =
                    getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    Toast.makeText(getApplicationContext(), "读不到这个文件",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                final byte[] buf = new byte[8192];
                int total = 0;
                int n;
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (total > 1024 * 1024) {
                        Toast.makeText(getApplicationContext(),
                                "文件过大（超过 1MB）", Toast.LENGTH_SHORT)
                                .show();
                        return;
                    }
                    out.write(buf, 0, n);
                }
            }
            text = out.toString("UTF-8");
        } catch (Throwable t) {
            Toast.makeText(getApplicationContext(),
                    "读文件失败：" + t.getMessage(), Toast.LENGTH_SHORT)
                    .show();
            return;
        }
        final String error = WorkshopSkinStore.install(this, text);
        if (error != null) {
            // The store's message already says which field or colour
            // value is wrong -- show it as-is, not a bare "文件无效".
            Toast.makeText(getApplicationContext(), "导入失败：" + error,
                    Toast.LENGTH_LONG).show();
            return;
        }
        String name = "";
        String label = "";
        try {
            final JSONObject json = new JSONObject(text);
            name = json.optString("name", "");
            label = json.optString("label", name);
        } catch (Throwable ignored) {
            // install() already validated the JSON; this cannot fail.
        }
        TactileTheme.setSkin(this, name);
        buzz(15);
        applyTheme();
        // Refresh the skin list at once, so the newly installed skin
        // is visible in the (rebuilt) list without reopening the
        // settings sheet -- the same rebuild the delete flow does
        // after removing a skin.
        if (skinListContainer != null) {
            buildSkinList(skinListContainer);
        }
        Toast.makeText(getApplicationContext(),
                "已安装「" + label + "」，正在使用", Toast.LENGTH_SHORT).show();
    }

    /** "#RRGGBB" (opaque) or "#AARRGGBB", upper-case hex. */
    private static String toHex(int color) {
        if ((color >>> 24) == 0xFF) {
            return String.format(java.util.Locale.US, "#%06X",
                    color & 0xFFFFFF);
        }
        return String.format(java.util.Locale.US, "#%08X", color);
    }

    private static final java.util.regex.Pattern HEX_COLOR_PATTERN =
            java.util.regex.Pattern.compile(
                    "^#([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})$");

    /** Parses "#RRGGBB" / "#AARRGGBB"; null when the text is not a
     *  legal hex colour. */
    private static Integer parseHexColor(String text) {
        if (text == null || !HEX_COLOR_PATTERN.matcher(text).matches()) {
            return null;
        }
        try {
            return Color.parseColor(text);
        } catch (Throwable t) {
            return null;
        }
    }

    /** A signature of the device caps the chips depend on; when it
     *  changes the chips rebuild. */
    private String chipCapsSignature() {
        return (awbModes == null ? 0 : awbModes.length) + "|"
                + exposureRange + "|" + isoRange + "|"
                + canMeterRegions + "|" + manualSensor;
    }

    /** Rebuild the pro-control chip rows from the device caps. */
    private void rebuildSettingsChips() {
        if (!settingsBuilt) return;
        if (wbChipRow != null) {
            wbChipRow.removeAllViews();
            if (awbModes != null) {
                for (int mode : CameraSettings.WB_OPTIONS) {
                    if (!containsInt(awbModes, mode)) continue;
                    addChip(wbChipRow, CameraSettings.wbLabel(mode), mode,
                            v -> setWb((Integer) v));
                }
            }
        }
        if (shutterChipRow != null) {
            shutterChipRow.removeAllViews();
            if (manualSensor) {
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
            if (manualSensor) {
                addChip(isoChipRow, "自动", CameraSettings.ISO_AUTO,
                        v -> setIso((Integer) v));
                for (int iso : CameraSettings.ISO_OPTIONS) {
                    if (!inRangeInt(isoRange, iso)) continue;
                    addChip(isoChipRow, String.valueOf(iso), iso,
                            v -> setIso((Integer) v));
                }
            }
        }
        if (maxIsoChipRow != null) {
            maxIsoChipRow.removeAllViews();
            if (manualSensor) {
                // Only caps the sensor can actually do: a 6400 chip
                // on a sensor that tops out at 3200 would be a lie,
                // and effectiveMaxIso would clamp it anyway.
                for (int maxIso : CameraSettings.MAX_ISO_OPTIONS) {
                    if (!inRangeInt(isoRange, maxIso)) continue;
                    addChip(maxIsoChipRow, String.valueOf(maxIso), maxIso,
                            v -> setMaxIso((Integer) v));
                }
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
        final TextView chip = chipButton(label);
        chip.setTag(value);
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                        dp(34));
        lp.rightMargin = dp(8);
        chip.setLayoutParams(lp);
        chip.setOnClickListener(v -> callback.onChip(v.getTag()));
        row.addView(chip);
    }

    /** Style a chip row's chips by whether their tag is the current value. */
    private void syncChipRow(LinearLayout row, Object current) {
        if (row == null) return;
        for (int i = 0; i < row.getChildCount(); i++) {
            final View child = row.getChildAt(i);
            if (!(child instanceof TextView)) continue;
            final TextView chip = (TextView) child;
            final boolean selected = current != null
                    && current.equals(chip.getTag());
            setChipSelected(chip, selected);
        }
    }

    // ------------------------------------------------------------------
    // Film bottom sheet (M3SheetView): a 2-column grid of film cards.
    // ------------------------------------------------------------------

    private void showFilmSheet() {
        if (filmSheet == null) return;
        buildFilmSheetContent();
        filmSheet.show((android.view.ViewGroup) rootView);
    }

    private void buildFilmSheetContent() {
        final android.widget.ScrollView scroll =
                new android.widget.ScrollView(this);
        filmSheetScroll = scroll;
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
                0, LayoutParams.WRAP_CONTENT, 1f));
        final TextView title = new TextView(this);
        title.setText("胶片暗盒库");
        title.setTextSize(16);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(theme.onSurface);
        titleCol.addView(title);
        final TextView sub = new TextView(this);
        sub.setText(FilmRollStore.getEngine(this)
                == FilmRollStore.ENGINE_FOTUFILM ? "Fotufilm" : "SpektraLab");
        sub.setTextSize(11);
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

        final LinearLayout paperRow = buildPaperRow();
        final LinearLayout.LayoutParams paperLp =
                new LinearLayout.LayoutParams(-1, -2);
        paperLp.bottomMargin = dp(12);
        content.addView(paperRow, paperLp);

        // Phase 4 (weather-develop): the scene row sits above the grid,
        // next to the paper row. SpektraLab only -- Fotufilm has no
        // scene recommendation.
        if (FilmRollStore.getEngine(this) != FilmRollStore.ENGINE_FOTUFILM) {
            final LinearLayout sceneRow = buildSceneRow();
            final LinearLayout.LayoutParams sceneLp =
                    new LinearLayout.LayoutParams(-1, -2);
            sceneLp.bottomMargin = dp(12);
            content.addView(sceneRow, sceneLp);
        }

        filmInfos = filmInfosForEngine();
        final GridLayout grid = new GridLayout(this);
        grid.setColumnCount(3);
        grid.setUseDefaultMargins(false);
        final int gap = dp(8);
        for (final FilmBoxArt.FilmInfo info : filmInfos) {
            final boolean selected = info.stockId.equals(selectedFilm);
            final LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            final GradientDrawable cardBg = new GradientDrawable();
            cardBg.setColor(selected ? theme.primaryContainer
                    : theme.surfaceContainer);
            cardBg.setCornerRadius(dp(10));
            cardBg.setStroke(dp(selected ? 2 : 1), selected ? theme.accent
                    : theme.outlineVariant);
            card.setBackground(cardBg);
            card.setPadding(dp(8), dp(8), dp(8), dp(8));
            final M3BoxArtView art = new M3BoxArtView(this);
            art.setInfo(info);
            final LinearLayout.LayoutParams artLp =
                    new LinearLayout.LayoutParams(-1, dp(72));
            card.addView(art, artLp);
            final TextView name = new TextView(this);
            name.setText(info.name);
            name.setTextSize(12);
            name.setTypeface(null, android.graphics.Typeface.BOLD);
            name.setTextColor(selected ? theme.onPrimaryContainer
                    : theme.onSurface);
            final LinearLayout.LayoutParams nameLp =
                    new LinearLayout.LayoutParams(-1, -2);
            nameLp.topMargin = dp(6);
            card.addView(name, nameLp);
            final TextView iso = new TextView(this);
            iso.setText(info.iso == null ? "" : info.iso
                    + (selected ? " · 已装入" : ""));
            iso.setTextSize(10);
            iso.setTextColor(selected ? theme.onPrimaryContainer
                    : theme.onSurfaceVariant);
            card.addView(iso);
            card.setOnClickListener(v -> {
                // Multi-step: the sheet stays open so the paper can be
                // picked next; it closes on the scrim, the Done pill
                // or Back. Rebuild to refresh the highlight and the
                // paper row, keeping the scroll position.
                final int keepY = filmSheetScroll == null ? 0
                        : filmSheetScroll.getScrollY();
                selectFilm(info.stockId, true);
                if (filmSheet != null) {
                    buildFilmSheetContent();
                    if (filmSheetScroll != null) {
                        filmSheetScroll.post(() ->
                                filmSheetScroll.scrollTo(0, keepY));
                    }
                }
            });
            final GridLayout.LayoutParams cardLp =
                    new GridLayout.LayoutParams();
            cardLp.width = 0;
            cardLp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            cardLp.setMargins(gap / 2, gap / 2, gap / 2, gap / 2);
            grid.addView(card, cardLp);
        }
        content.addView(grid, new LinearLayout.LayoutParams(-1, -2));
        AppFonts.applyTo(scroll);
        filmSheet.setContent(scroll);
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
        if (paperSheet != null && paperSheet.isShowing()) {
            // One level up: the dismiss listener brings the film sheet back.
            paperSheet.hide();
            return;
        }
        if (filmSheet != null && filmSheet.isShowing()) {
            filmSheet.hide();
            return;
        }
        if (settingsSheet != null && settingsSheet.isShowing()) {
            settingsSheet.hide();
            return;
        }
        super.onBackPressed();
    }

    // ------------------------------------------------------------------
    // Hardware shutter button (Sony Xperia and friends): the two-stage
    // physical button sends KEYCODE_FOCUS at half press and
    // KEYCODE_CAMERA at full press. Everything else (volume, back)
    // keeps its system behaviour.
    // ------------------------------------------------------------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        final int code = event.getKeyCode();
        if (code != KeyEvent.KEYCODE_CAMERA
                && code != KeyEvent.KEYCODE_FOCUS) {
            return super.dispatchKeyEvent(event);
        }
        // Always consume both keys, even when the press is ignored
        // below: an unhandled KEYCODE_CAMERA can make the system
        // launch the default camera app over this one. Key repeat
        // (a held button) never re-fires: one press, one action.
        if (event.getAction() == KeyEvent.ACTION_DOWN
                && event.getRepeatCount() == 0) {
            if (code == KeyEvent.KEYCODE_CAMERA) {
                onHardwareShutterPress();
            } else {
                onHardwareHalfPress();
            }
        } else if (event.getAction() == KeyEvent.ACTION_UP
                && code == KeyEvent.KEYCODE_FOCUS) {
            onHardwareHalfRelease();
        }
        return true;
    }

    /** True while any sheet (settings, film, paper, colour picker,
     *  custom-slot editor) is up. The hardware button does not shoot
     *  or focus behind a sheet -- the user is picking a film, not
     *  framing -- and the press is swallowed, not queued. */
    private boolean anySheetShowing() {
        return (settingsSheet != null && settingsSheet.isShowing())
                || (filmSheet != null && filmSheet.isShowing())
                || (paperSheet != null && paperSheet.isShowing())
                || (colorPickerSheet != null && colorPickerSheet.isShowing())
                || (slotEditorSheet != null && slotEditorSheet.isShowing());
    }

    /** Full press: exactly the on-screen shutter's path -- same
     *  rendering/roll guards, haptic, sound, screen fill and flash
     *  precapture -- so a hardware shot is indistinguishable from a
     *  tapped one in either skin, front or rear. Capture fires on
     *  the press, not the release, like a real shutter. */
    private void onHardwareShutterPress() {
        if (anySheetShowing()) return;
        takePicture();
    }

    /** Half press: focus + meter at the centre, through the same
     *  path as a centre tap (focus box, AF trigger, AE regions,
     *  re-meter). Manual focus is left alone: the user dialled it
     *  in deliberately, and unlike a viewfinder tap a half-press
     *  is not a request to abandon it. On a fixed-focus front lens
     *  the stored MF is inert, so the half-press still focuses. */
    private void onHardwareHalfPress() {
        if (anySheetShowing() || rendering || previewView == null) return;
        if (CameraSettings.getFocusMode(this) == CameraSettings.FOCUS_MANUAL
                && canManualFocus()) return;
        halfPressFocusActive = true;
        onViewfinderTap(previewView.getWidth() / 2f,
                previewView.getHeight() / 2f);
    }

    /** Half-press released: drop the centre lock and go back to
     *  continuous AF, like letting go of a real shutter button.
     *  Only an engaged half-press unlocks (see halfPressFocusActive).
     *  A full press taken while half-held keeps the locked regions
     *  for the still; the release afterwards just clears them. */
    private void onHardwareHalfRelease() {
        if (!halfPressFocusActive) return;
        halfPressFocusActive = false;
        tapFocusRegions = null;
        focusTapRegions = null;
        if (focusTapInFlight) {
            // Invalidate the pending trigger's timeout/lock watch so
            // a late AF result cannot re-lock after the release.
            focusTapInFlight = false;
            focusTapGeneration++;
        }
        if (overlayView != null) overlayView.hideFocusBox();
        // While a still is in flight, do not queue a cancel frame +
        // repeating-request re-issue into the capture session; the
        // cleared regions take effect on the next preview refresh.
        if (!rendering) cancelAfTrigger();
    }

    // ------------------------------------------------------------------
    // Detail pass: lens resolution, capability caps, and the shared
    // capture-request builder.
    // ------------------------------------------------------------------

    /** Resolve the zoom ratios and read the main camera's caps, without
     *  opening the camera. Called once in onCreate (so the controls are
     *  correct from the first frame). The main camera is the CDD primary
     *  rear camera (lowest numeric rear id). A logical multi-camera
     *  reports every physical focal length at once, so the zoom ratios
     *  come straight from its focal list: the reference (1x) is the
     *  focal whose 35 mm equivalent is closest to 24 mm, and every other
     *  focal becomes a ratio to it (e.g. 0.6x, 1x, 5x). The old code
     *  divided the tele focal by the WIDEST focal instead of the main
     *  one, so the tele ratio was wrong and the switch looked dead.
     *  A camera that reports no focals gets a single 1x ratio. */
    private void resolveZoomLenses() {
        zoomRatios = new float[]{1f};
        zoomLabels = new String[]{"1×"};
        try {
            final CameraManager manager =
                    (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            final String[] ids = manager.getCameraIdList();
            String firstId = null;
            String main = null;
            int mainNum = Integer.MAX_VALUE;
            String front = null;
            int frontNum = Integer.MAX_VALUE;
            for (String id : ids) {
                if (firstId == null) firstId = id;
                final CameraCharacteristics c = manager.getCameraCharacteristics(id);
                final Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing == null) continue;
                final int num = parseCameraId(id);
                if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
                    // The front camera: lowest numeric front id, the
                    // same CDD-primary rule the rear main camera
                    // follows. No vendor ids, no physical routing.
                    if (front == null || num < frontNum) {
                        front = id;
                        frontNum = num;
                    }
                    continue;
                }
                if (facing != CameraCharacteristics.LENS_FACING_BACK) continue;
                if (main == null || num < mainNum) {
                    main = id;
                    mainNum = num;
                }
            }
            frontId = front;
            mainId = main != null ? main : firstId;
            if (main == null && front != null && front.equals(mainId)) {
                // No rear camera at all: the only camera is the front
                // one, so the page opens on it (mirrored preview,
                // front orientation) and the flip button stays hidden
                // -- there is no rear to flip to. The cold-start
                // rear default applies whenever a rear camera exists.
                frontFacing = true;
            }
            if (mainId != null) {
                // Every rear physical lens contributes its 35 mm
                // equivalent focal: the logical camera's own list first,
                // then each of its physical cameras, then any other
                // standalone rear camera. Several OEMs (Xiaomi included)
                // report a single focal for the logical camera, so
                // reading only that list left build #37 with a lone 1×.
                final java.util.ArrayList<Float> equivs =
                        new java.util.ArrayList<>();
                final java.util.HashSet<String> seen =
                        new java.util.HashSet<>();
                collectEquivFocals(manager, mainId, equivs, seen);
                // Four-segment design: the equivalent focals are still
                // collected from every rear lens (logical camera, its
                // physical lenses, standalone rear cameras) -- the
                // reference focal and the widest focal both come from
                // this list -- but no segment -> lens map is built any
                // more: no segment is routed to a physical lens.
                // Physical-camera characteristics need API 29+:
                // getCameraCharacteristics on a physical id is not
                // legal on 28 (the call throws), so the guard is Q,
                // not P. The P check used to silently drop every
                // physical lens on API 28, and the zoom table lost the
                // ultra-wide and tele segments there.
                if (android.os.Build.VERSION.SDK_INT
                        >= android.os.Build.VERSION_CODES.Q) {
                    try {
                        final CameraCharacteristics mainChars =
                                manager.getCameraCharacteristics(mainId);
                        final java.util.Set<String> physical =
                                mainChars.getPhysicalCameraIds();
                        if (physical != null) {
                            for (String pid : physical) {
                                collectEquivFocals(manager, pid, equivs, seen);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                for (String id : ids) {
                    try {
                        final CameraCharacteristics c =
                                manager.getCameraCharacteristics(id);
                        final Integer facing =
                                c.get(CameraCharacteristics.LENS_FACING);
                        if (facing == null
                                || facing != CameraCharacteristics.LENS_FACING_BACK) {
                            continue;
                        }
                        collectEquivFocals(manager, id, equivs, seen);
                    } catch (Throwable ignored) {
                    }
                }
                if (!equivs.isEmpty()) {
                    // Reference (1x): the equivalent focal closest to 24 mm.
                    float ref = equivs.get(0);
                    float refDiff = Float.MAX_VALUE;
                    for (float e : equivs) {
                        final float diff = Math.abs(e - 24f);
                        if (diff < refDiff) {
                            refDiff = diff;
                            ref = e;
                        }
                    }
                    // Phase 6 lens diagnosis: the reference the target
                    // lookup measures ratios against.
                    lensDiagRefFocal = ref;
                    // Four segments, Snapseed style, as target
                    // equivalent focals: the widest lens, the main lens,
                    // and 2x / 3x the main lens. The main lens is the
                    // logical camera's own equivalent focal -- NOT the
                    // reference focal. The old table assumed the two
                    // were the same, which holds on most devices (the
                    // reference is usually the main lens) but not on
                    // vivo: the X200 Ultra's logical camera takes
                    // ratio 1.0 as its 14 mm ultra-wide, so ref is
                    // 14.0 while the main lens is 34.9 mm, and the old
                    // fixed [widest, 1, 2, 3] multiples came out as
                    // [14, 28, 42] mm -- no 35 mm stop at all, and no
                    // stop the HAL would switch to the main lens for
                    // (see lens-diag_0_f39b). The ratios are target /
                    // ref, so on a Xiaomi 15 the table is unchanged
                    // ([14, 23, 46, 69] mm at 0.619 / 1.0 / 2.0 /
                    // 3.0) and on vivo it is [14, 35, 70, 105] mm at
                    // 1.0 / 2.49 / 4.99 / 7.48. The ratios are only
                    // ever sent to the HAL as CONTROL_ZOOM_RATIO
                    // (API 30+) or a crop region (below 30) -- no
                    // segment is routed to a physical lens and no
                    // session is ever rebuilt for a switch, so the HAL
                    // itself decides which physical lens takes the
                    // shot. A 3x stop is the telephoto on a device
                    // whose HAL switches there; on one whose HAL does
                    // not, it is a main-camera digital zoom --
                    // graceful, never forced. The 85 mm telephoto is
                    // not in vivo's physicalIds at all, so whether
                    // the 105 mm stop reaches a telephoto is entirely
                    // the HAL's call at ratio ~7.5 -- the code never
                    // assumes a telephoto id. The 2.6x native-
                    // telephoto segment is gone: the HAL would not
                    // engage the telephoto at 2.57 by ratio, and
                    // forcing it by routing errored the device
                    // (builds #111/#112).
                    final Float mainFocal =
                            firstEquivFocal(manager, mainId);
                    // Unreadable logical focal: fall back to the
                    // reference, which reproduces the old table
                    // exactly ([widest, 1, 2, 3] against ref).
                    final float mainEquiv = mainFocal != null
                            ? mainFocal.floatValue() : ref;
                    zoomMainRatio = mainEquiv / ref;
                    final java.util.ArrayList<Float> targets =
                            new java.util.ArrayList<>();
                    float widest = Float.MAX_VALUE;
                    for (float e : equivs) {
                        if (e < widest) widest = e;
                    }
                    if (widest / mainEquiv < 0.95f) targets.add(widest);
                    targets.add(mainEquiv);
                    targets.add(2f * mainEquiv);
                    targets.add(3f * mainEquiv);
                    final java.util.ArrayList<Float> segments =
                            new java.util.ArrayList<>();
                    for (float t : targets) segments.add(t / ref);
                    final int n = segments.size();
                    zoomRatios = new float[n];
                    zoomLabels = new String[n];
                    // No routing anywhere: every segment is the
                    // logical camera with HAL zoom. The arrays stay
                    // allocated (all null) so the clip / reachability
                    // / clamp machinery keeps working unchanged -- a
                    // null entry simply means "no lens behind this
                    // segment".
                    zoomPhysicalIds = new String[n];
                    zoomDirectIds = new String[n];
                    zoomMinFocus = new float[n];
                    for (int i = 0; i < n; i++) {
                        final float r = segments.get(i);
                        zoomRatios[i] = r;
                        zoomLabels[i] = focalLabel(r, ref);
                        float mf = minFocusForRatio(manager, ids, r, ref);
                        if (mf <= 0f && !anyLensForRatio(equivs, r, ref)) {
                            // No lens owns this ratio (2x/3x are HAL-zoom
                            // stops, not lenses): manual focus still
                            // needs a limit, so fall back to the main
                            // lens's -- the shot is usually on the main
                            // camera, and the HAL clamps a distance the
                            // active lens cannot reach. Without this,
                            // MF would be dead on 2x/3x. A lens that
                            // owns the ratio but is fixed-focus still
                            // reports 0 and still disables MF -- the
                            // fallback only fires when no lens matches.
                            // The main lens's ratio is mainEquiv / ref,
                            // not 1.0: on vivo 1.0 is the ultra-wide, and
                            // falling back to its focus limit would
                            // cap manual focus at the wrong lens.
                            mf = minFocusForRatio(manager, ids,
                                    mainEquiv / ref, ref);
                        }
                        zoomMinFocus[i] = mf;
                    }
                }
            }
            readCaps(manager, mainId);
            // Phase 6: clip the zoom table to the HAL's zoom-ratio range
            // (see clipZoomRatiosToRange).
            clipZoomRatiosToRange();
            // Phase 6 lens diagnosis: the startup enumeration (see
            // logLensDiagHeader). Read-only; it cannot throw out of
            // here (its own try/catch), so a diagnosis failure never
            // costs the zoom table.
            logLensDiagHeader(manager, ids);
        } catch (Throwable ignored) {
            // The open path reports the same failure loudly; here the
            // controls just stay in their defaults (caps null = hidden).
            onZoomResolveFailed();
        }
        if (mainId == null && !zoomResolveRetryPending) {
            // An empty camera list without a throw (the camera service
            // briefly reports cameras=[] right after a HAL crash) is
            // the same failure as a throw -- retry, don't conclude
            // "no camera" yet.
            onZoomResolveFailed();
        }
    }

    /** fix108: what happens when the lens enumeration fails (a throw
     *  or an empty camera list). Three stages, never a loop: one
     *  immediate re-enumeration (the old Phase 6 retry), one delayed
     *  retry ~700 ms later (the camera service recovers within a
     *  second of a HAL crash -- the #108 lens-diag shows cameras=[]
     *  for under a second, then cameras=[0,1] again), and only then
     *  give up with mainId null. Idempotent: a call while a delayed
     *  retry is already pending does nothing. */
    private void onZoomResolveFailed() {
        if (!zoomResolveRetried) {
            zoomResolveRetried = true;
            resolveZoomLenses();
            return;
        }
        if (!zoomResolveDelayedRetried) {
            zoomResolveDelayedRetried = true;
            zoomResolveRetryPending = true;
            mainHandler.postDelayed(zoomResolveRetryRunnable, 700);
            return;
        }
        if (zoomResolveRetryPending) return;
        android.util.Log.w("CameraActivity",
                "resolveZoomLenses failed, mainId=null");
        mainId = null;
    }

    /**
     * Phase 6: clip the zoom table to what the device can actually
     * use, so the UI segments, the persisted ratio, zoomFactor and
     * currentMinFocus all read from one table. A HAL whose range tops
     * out below the longest lens (a 5x lens behind a 4x range) used to
     * leave the 5x segment in the UI while clampZoom silently pressed
     * the request to 4x -- the switch looked dead and the stored value
     * disagreed with the shot. Segments outside the range never reach
     * the UI. The segment nearest 1x is always kept, so the table is
     * never empty and syncAllControls' 0.05-tolerance search always
     * finds the stored value (clampZoom snaps to the table; see there).
     *
     * <p>Four-segment design: every segment is HAL zoom on the
     *  logical camera (no routing), so a segment outside the HAL range
     *  is clipped (see segmentReachable). All five parallel arrays move
     *  together, so the labels, focus limits and (null) lens ids stay
     *  aligned with the ratios.
     */
    private void clipZoomRatiosToRange() {
        if (zoomRatioRange == null || zoomRatios == null
                || zoomRatios.length <= 1) return;
        final java.util.ArrayList<Integer> kept =
                new java.util.ArrayList<>();
        for (int i = 0; i < zoomRatios.length; i++) {
            if (segmentReachable(i)) kept.add(i);
        }
        if (kept.isEmpty()) {
            // Nothing in range (a HAL that starts above 1x): keep the
            // segment nearest 1x so the switch still has an anchor.
            kept.add(anchorSegmentIndex());
        }
        if (kept.size() == zoomRatios.length) return;
        final float[] ratios = new float[kept.size()];
        final String[] labels = new String[kept.size()];
        final float[] focus = new float[kept.size()];
        final String[] physical = new String[kept.size()];
        final String[] direct = new String[kept.size()];
        for (int j = 0; j < kept.size(); j++) {
            final int i = kept.get(j);
            ratios[j] = zoomRatios[i];
            labels[j] = zoomLabels[i];
            focus[j] = zoomMinFocus != null && i < zoomMinFocus.length
                    ? zoomMinFocus[i] : 0f;
            physical[j] = zoomPhysicalIds != null && i < zoomPhysicalIds.length
                    ? zoomPhysicalIds[i] : null;
            direct[j] = zoomDirectIds != null && i < zoomDirectIds.length
                    ? zoomDirectIds[i] : null;
        }
        zoomRatios = ratios;
        zoomLabels = labels;
        zoomMinFocus = focus;
        zoomPhysicalIds = physical;
        zoomDirectIds = direct;
    }

    /** Four-segment design: true when a zoom segment can actually be
     *  used. Every segment is HAL zoom on the logical camera now (no
     *  routing), so the HAL zoom range decides (with the same 0.05
     *  tolerance as the clip), and with no range only 1x and above
     *  are reachable -- the crop path can only zoom in, never out. */
    private boolean segmentReachable(int i) {
        final float r = zoomRatios[i];
        if (zoomRatioRange != null) {
            return r >= zoomRatioRange.getLower() - 0.05f
                    && r <= zoomRatioRange.getUpper() + 0.05f;
        }
        return r >= 1f - 0.05f;
    }

    /** The segment nearest 1x (the camera itself), or 0 when the
     *  table is empty. */
    private int anchorSegmentIndex() {
        int best = 0;
        if (zoomRatios != null) {
            for (int i = 1; i < zoomRatios.length; i++) {
                if (Math.abs(zoomRatios[i] - 1f)
                        < Math.abs(zoomRatios[best] - 1f)) best = i;
            }
        }
        return best;
    }

    /** The segment index the stored ratio snaps to (the same 0.05
     *  window as the UI search), or -1 when the table is unavailable. */
    private int segmentIndexForRatio(float ratio) {
        if (zoomRatios == null) return -1;
        for (int i = 0; i < zoomRatios.length; i++) {
            if (Math.abs(zoomRatios[i] - ratio) < 0.05f) return i;
        }
        return -1;
    }

    /** Focal-length segment label, Snapseed style: the 35 mm equivalent
     *  focal of the segment, computed at runtime from its ratio and the
     *  reference focal -- "14mm", "23mm", "46mm", "69mm" on a Xiaomi 15
     *  (ref 23.1 mm). Never hardcoded: another device's refFocal moves
     *  every label with it. Falls back to the ratio label when the
     *  inputs are unusable (cannot happen from resolveZoomLenses). */
    private static String focalLabel(float ratio, float refFocal) {
        if (ratio <= 0f || refFocal <= 0f) {
            return CameraSettings.zoomLabel(ratio);
        }
        return Math.round(ratio * refFocal) + "mm";
    }

    /** True when some reported equivalent focal gives {@code ratio}
     *  (same 5% window as the old lens merge) -- i.e. a real lens owns
     *  the segment, as opposed to a fixed HAL-zoom stop like 2x/3x. */
    private static boolean anyLensForRatio(
            java.util.ArrayList<Float> equivs, float ratio, float ref) {
        if (equivs == null || ref <= 0f) return false;
        for (float e : equivs) {
            if (Math.abs(e / ref - ratio) / ratio < 0.05f) return true;
        }
        return false;
    }

    /**
     * Phase 6 lens diagnosis, step 0: one line to Logcat and to
     * lens-diag.txt. The file lives in filesDir (append) with a copy
     * at /sdcard/Android/media/app.spektralab/lens-diag.txt -- the
     * same route java-crash.txt takes, so the user can pull it with a
     * file manager and send it back. Never throws and never touches
     * the UI or the switching logic: a diagnosis failure must not
     * cost a shot. Lines carry their own timestamp, so they still
     * read in order when the file was capped and restarted.
     */
    /** Serial background writer for lensDiag: the switch line is
     *  logged from the camera callback thread, and the file append
     *  plus full copy to shared storage used to block that thread
     *  on every segment tap. */
    private static final java.util.concurrent.ExecutorService
            LENS_DIAG_WRITER =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                final Thread t = new Thread(r, "lens-diag");
                t.setDaemon(true);
                return t;
            });

    private void lensDiag(String line) {
        final String stamped = System.currentTimeMillis() + " " + line;
        android.util.Log.d("LensDiag", stamped);
        LENS_DIAG_WRITER.execute(() -> lensDiagWrite(stamped));
    }

    private void lensDiagWrite(String stamped) {
        synchronized (LENS_DIAG_LOCK) {
            try {
                final java.io.File f =
                        new java.io.File(getFilesDir(), "lens-diag.txt");
                if (f.length() > 128 * 1024) f.delete();
                try (java.io.FileOutputStream out =
                        new java.io.FileOutputStream(f, true)) {
                    out.write((stamped + "\n").getBytes(
                            java.nio.charset.StandardCharsets.UTF_8));
                }
            } catch (Throwable ignored) {
                return;
            }
            try {
                final java.io.File dir =
                        new java.io.File("/sdcard/Android/media/app.spektralab");
                if (!dir.isDirectory()) dir.mkdirs();
                final java.io.File src =
                        new java.io.File(getFilesDir(), "lens-diag.txt");
                final java.io.File dst = new java.io.File(dir, "lens-diag.txt");
                try (java.io.FileInputStream in = new java.io.FileInputStream(src);
                     java.io.FileOutputStream out =
                             new java.io.FileOutputStream(dst, false)) {
                    final byte[] chunk = new byte[8192];
                    int n;
                    while ((n = in.read(chunk)) > 0) out.write(chunk, 0, n);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Phase 6 lens diagnosis: the startup enumeration. Logs mainId,
     * whether it is a logical camera, every camera id with its 35 mm
     * equivalent focals, the physical ids of mainId with theirs, the
     * HAL zoom-ratio range, and the zoom table the UI was built from.
     * The three 2.6x hypotheses turn on exactly these facts -- H1:
     * mainId is not the logical camera at all; H2: the still size the
     * telephoto cannot take; H3: the HAL's own switch threshold.
     * Read-only: it re-reads characteristics and writes nothing but
     * the diag file. The model string is logged as data only (which
     * phone sent the file back); no decision anywhere branches on it.
     */
    private void logLensDiagHeader(CameraManager manager, String[] ids) {
        try {
            lensDiag("=== lens diag session model=" + android.os.Build.MODEL
                    + " sdk=" + android.os.Build.VERSION.SDK_INT + " ===");
            final StringBuilder all = new StringBuilder("cameras=[");
            if (ids != null) {
                for (int i = 0; i < ids.length; i++) {
                    if (i > 0) all.append(',');
                    all.append(ids[i]);
                }
            }
            all.append(']');
            lensDiag(all.toString());
            lensDiag("mainId=" + mainId);
            lensDiag("frontId=" + frontId);
            if (manager != null && ids != null) {
                for (String id : ids) {
                    try {
                        final CameraCharacteristics c =
                                manager.getCameraCharacteristics(id);
                        final Integer facing =
                                c.get(CameraCharacteristics.LENS_FACING);
                        final String facingStr = facing == null ? "?"
                                : facing == CameraCharacteristics.LENS_FACING_BACK
                                ? "BACK"
                                : facing == CameraCharacteristics.LENS_FACING_FRONT
                                ? "FRONT" : "EXT";
                        final StringBuilder sb = new StringBuilder(
                                "cam id=" + id + " facing=" + facingStr);
                        final float firstEquiv = lensDiagNoteEquiv(id, c);
                        if (firstEquiv > 0f) {
                            sb.append(" equiv=[");
                            final float[] focals = c.get(
                                    CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
                            final android.util.SizeF sensor = c.get(
                                    CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
                            final float crop = 43.27f / (float) Math.hypot(
                                    sensor.getWidth(), sensor.getHeight());
                            boolean first = true;
                            for (float f : focals) {
                                if (f <= 0f) continue;
                                if (!first) sb.append(',');
                                first = false;
                                sb.append(String.format(java.util.Locale.US,
                                        "%.1f", f * crop));
                            }
                            sb.append(']');
                        } else {
                            sb.append(" equiv=?");
                        }
                        lensDiag(sb.toString());
                    } catch (Throwable ignored) {
                        lensDiag("cam id=" + id + " unreadable");
                    }
                }
            }
            if (manager != null && mainId != null) {
                try {
                    final CameraCharacteristics mc =
                            manager.getCameraCharacteristics(mainId);
                    boolean logical = false;
                    if (android.os.Build.VERSION.SDK_INT
                            >= android.os.Build.VERSION_CODES.P) {
                        final int[] caps = mc.get(
                                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
                        if (caps != null) {
                            for (int cap : caps) {
                                if (cap == CameraCharacteristics
                                        .REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) {
                                    logical = true;
                                    break;
                                }
                            }
                        }
                    }
                    lensDiag("mainId=" + mainId + " logical="
                            + (logical ? "yes" : "no"));
                    if (android.os.Build.VERSION.SDK_INT
                            >= android.os.Build.VERSION_CODES.Q) {
                        final java.util.Set<String> physical =
                                mc.getPhysicalCameraIds();
                        final StringBuilder sb =
                                new StringBuilder("physicalIds=[");
                        if (physical != null) {
                            boolean first = true;
                            for (String pid : physical) {
                                if (!first) sb.append(',');
                                first = false;
                                sb.append(pid);
                                try {
                                    final CameraCharacteristics pc =
                                            manager.getCameraCharacteristics(pid);
                                    final float e = lensDiagNoteEquiv(pid, pc);
                                    if (e > 0f) {
                                        sb.append("~").append(String.format(
                                                java.util.Locale.US, "%.1f", e));
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                        sb.append(']');
                        lensDiag(sb.toString());
                    }
                } catch (Throwable ignored) {
                    lensDiag("mainId=" + mainId + " logical=?");
                }
            }
            lensDiag("zoomRatioRange=" + (zoomRatioRange == null ? "null"
                    : zoomRatioRange.getLower() + ".."
                    + zoomRatioRange.getUpper()));
            final StringBuilder tb = new StringBuilder("zoomTable=[");
            for (int i = 0; i < zoomRatios.length; i++) {
                if (i > 0) tb.append(',');
                tb.append(zoomLabels != null && i < zoomLabels.length
                        ? zoomLabels[i] : String.valueOf(zoomRatios[i]));
            }
            tb.append("] refFocal=").append(String.format(
                    java.util.Locale.US, "%.1f", lensDiagRefFocal));
            lensDiag(tb.toString());
        } catch (Throwable ignored) {
        }
    }

    /**
     * Phase 6 lens diagnosis: the first 35 mm equivalent focal of one
     * camera (same 43.27 mm / sensor-diagonal math as
     * collectEquivFocals), recorded for the target-lens lookup. 0 when
     * the camera cannot be read. First write wins; the same id read
     * twice (a physical id that is also a standalone id) yields the
     * same value either way.
     */
    private float lensDiagNoteEquiv(String id, CameraCharacteristics c) {
        try {
            final float[] focals = c.get(
                    CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            final android.util.SizeF sensor = c.get(
                    CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
            if (focals == null || focals.length == 0 || sensor == null
                    || sensor.getWidth() <= 0 || sensor.getHeight() <= 0) {
                return 0f;
            }
            final float crop = 43.27f / (float) Math.hypot(
                    sensor.getWidth(), sensor.getHeight());
            for (float f : focals) {
                if (f > 0f) {
                    final float equiv = f * crop;
                    if (!lensDiagEquivById.containsKey(id)) {
                        lensDiagEquivById.put(id, equiv);
                    }
                    return equiv;
                }
            }
        } catch (Throwable ignored) {
        }
        return 0f;
    }

    /** Phase 6 lens diagnosis: the segment label for a ratio, or the
     *  ratio itself when the table has no such segment. */
    private String lensDiagZoomLabel(float ratio) {
        if (zoomLabels != null && zoomRatios != null) {
            for (int i = 0; i < zoomRatios.length
                    && i < zoomLabels.length; i++) {
                if (Math.abs(zoomRatios[i] - ratio) < 0.05f) {
                    return zoomLabels[i];
                }
            }
        }
        return String.format(java.util.Locale.US, "%.2fx", ratio);
    }

    /**
     * Phase 6 lens diagnosis: the camera id whose equiv focal is
     * nearest to {@code ratio} x the reference focal, or "?" when
     * nothing is within the 5% merge window. Diagnostic only; the
     * switching logic never reads this.
     */
    private String lensDiagTargetId(float ratio) {
        String best = "?";
        float bestDiff = Float.MAX_VALUE;
        for (java.util.Map.Entry<String, Float> e
                : lensDiagEquivById.entrySet()) {
            final float r = e.getValue() / lensDiagRefFocal;
            final float d = Math.abs(r - ratio);
            if (d < bestDiff) {
                bestDiff = d;
                best = e.getKey();
            }
        }
        if (bestDiff > 0.05f * ratio) return "?";
        return best;
    }

    /**
     * Phase 6 lens diagnosis: the physical lens the HAL is actually
     * using for this result, or "无此key" when the session is not a
     * logical-camera session -- which is itself H1 evidence -- or
     * "API<28" below API 28.
     */
    private String lensDiagActiveId(TotalCaptureResult result) {
        if (android.os.Build.VERSION.SDK_INT
                < android.os.Build.VERSION_CODES.P) return "API<28";
        if (result == null) return "无此key";
        try {
            final String id = result.get(
                    CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID);
            return id == null ? "无此key" : id;
        } catch (Throwable ignored) {
            return "无此key";
        }
    }

    /** Phase 6 Scheme A: one camera's first 35 mm equivalent focal,
     *  or null when it cannot be read. The first focal is the
     *  convention everywhere else here too (see lensDiagNoteEquiv);
     *  a lens that reports several focals is a zoom lens, and its
     *  wide end is the segment it belongs to. */
    private static Float firstEquivFocal(CameraManager manager, String id) {
        if (manager == null || id == null) return null;
        try {
            final CameraCharacteristics c =
                    manager.getCameraCharacteristics(id);
            final float[] focals = c.get(
                    CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            final android.util.SizeF sensor = c.get(
                    CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
            if (focals == null || focals.length == 0 || sensor == null
                    || sensor.getWidth() <= 0 || sensor.getHeight() <= 0) {
                return null;
            }
            final float crop = 43.27f / (float) Math.hypot(
                    sensor.getWidth(), sensor.getHeight());
            for (float f : focals) {
                if (f > 0f) return f * crop;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Phase 6 Scheme A: the camera id whose 35 mm equivalent focal
     *  gives {@code ratio} (within the same 5% merge window as the
     *  zoom list), or null when no entry in the map matches. */
    private static String findIdForRatio(
            java.util.Map<String, Float> equivById, float ratio, float ref) {
        if (equivById == null || ref <= 0f) return null;
        for (java.util.Map.Entry<String, Float> e : equivById.entrySet()) {
            final float r = e.getValue() / ref;
            if (Math.abs(r - ratio) / ratio < 0.05f) return e.getKey();
        }
        return null;
    }

    /** Add one camera's 35 mm equivalent focal lengths to {@code out}.
     *  Each camera is read in its own try and counted once ({@code seen}),
     *  so a bad characteristic or a repeated id cannot hide the rest. */
    private void collectEquivFocals(CameraManager manager, String cameraId,
            java.util.ArrayList<Float> out, java.util.HashSet<String> seen) {
        if (manager == null || cameraId == null || seen.contains(cameraId)) return;
        seen.add(cameraId);
        try {
            final CameraCharacteristics c =
                    manager.getCameraCharacteristics(cameraId);
            final float[] focals = c.get(
                    CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            final android.util.SizeF sensor = c.get(
                    CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
            if (focals == null || focals.length == 0 || sensor == null
                    || sensor.getWidth() <= 0 || sensor.getHeight() <= 0) return;
            final float crop = 43.27f / (float) Math.hypot(
                    sensor.getWidth(), sensor.getHeight());
            for (float f : focals) {
                if (f > 0f) out.add(f * crop);
            }
        } catch (Throwable ignored) {
        }
    }

    /** The smallest LENS_INFO_MINIMUM_FOCUS_DISTANCE (diopters) among
     *  the rear cameras whose 35 mm equivalent focal gives {@code ratio}
     *  (within the same 5% merge window as the zoom list), or 0 when
     *  none of them can focus manually. The logical camera and its
     *  physical lenses are all scanned, so the main lens's own value
     *  is included. Each camera is read in its own try, so one bad
     *  characteristic cannot hide the rest. */
    private float minFocusForRatio(CameraManager manager, String[] ids,
            float ratio, float ref) {
        float best = Float.MAX_VALUE;
        boolean any = false;
        if (manager != null && ids != null) {
            for (String id : ids) {
                final Float v = minFocusForCamera(manager, id, ratio, ref, true);
                if (v != null) {
                    if (v < best) best = v;
                    any = true;
                }
            }
        }
        // Physical lenses of the logical camera: their ids are not in
        // getCameraIdList on some devices, so scan them too. API 29+
        // (see resolveZoomLenses): reading a physical id below that
        // throws, so the guard is Q, not P.
        if (android.os.Build.VERSION.SDK_INT
                >= android.os.Build.VERSION_CODES.Q && mainId != null) {
            try {
                final CameraCharacteristics mainChars =
                        manager.getCameraCharacteristics(mainId);
                final java.util.Set<String> physical =
                        mainChars.getPhysicalCameraIds();
                if (physical != null) {
                    for (String pid : physical) {
                        final Float v = minFocusForCamera(
                                manager, pid, ratio, ref, false);
                        if (v != null) {
                            if (v < best) best = v;
                            any = true;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (!any) return 0f;
        return best == Float.MAX_VALUE ? 0f : best;
    }

    /** One camera's minimum focus distance when its 35 mm equivalent
     *  focal gives {@code ratio}, or null when it cannot produce that
     *  ratio (or cannot be read). A missing characteristic is read as
     *  0 (fixed-focus), never as an exception. Physical lenses have no
     *  facing of their own, so the facing check is skipped for them. */
    private Float minFocusForCamera(CameraManager manager, String id,
            float ratio, float ref, boolean checkFacing) {
        if (manager == null || id == null || ref <= 0f) return null;
        try {
            final CameraCharacteristics c = manager.getCameraCharacteristics(id);
            if (checkFacing) {
                final Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing == null
                        || facing != CameraCharacteristics.LENS_FACING_BACK) {
                    return null;
                }
            }
            final float[] focals = c.get(
                    CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            final android.util.SizeF sensor = c.get(
                    CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
            if (focals == null || focals.length == 0 || sensor == null
                    || sensor.getWidth() <= 0 || sensor.getHeight() <= 0) {
                return null;
            }
            final float crop = 43.27f / (float) Math.hypot(
                    sensor.getWidth(), sensor.getHeight());
            boolean matches = false;
            for (float f : focals) {
                if (f <= 0f) continue;
                final float r = f * crop / ref;
                if (Math.abs(r - ratio) / ratio < 0.05f) {
                    matches = true;
                    break;
                }
            }
            if (!matches) return null;
            final Float mf = c.get(
                    CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
            return mf == null ? 0f : mf.floatValue();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Read the chosen camera's capability caps. Anything unknown stays
     *  null / false, and syncAllControls hides the control that
     *  needs it -- a phone that cannot do something never offers it. */
    private void readCaps(CameraManager manager, String cameraId) {
        Integer capsFacing = null;
        evRange = null;
        evStep = null;
        hasFlash = false;
        awbModes = null;
        noiseReductionModes = null;
        canMeterRegions = false;
        activeArray = null;
        manualSensor = false;
        minFocusDistance = -1f;
        exposureRange = null;
        isoRange = null;
        maxZoom = 1f;
        zoomRatioRange = null;
        if (manager == null || cameraId == null) return;
        try {
            final CameraCharacteristics c = manager.getCameraCharacteristics(cameraId);
            capsFacing = c.get(CameraCharacteristics.LENS_FACING);
            evRange = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
            evStep = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
            final Boolean flash = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            hasFlash = flash != null && flash;
            awbModes = c.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES);
            noiseReductionModes =
                    c.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES);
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
            // Manual focus: the lens's minimum focus distance in
            // diopters. Null (or 0) means a fixed-focus lens -- MF is
            // unavailable on this camera.
            final Float minFocus = c.get(
                    CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
            if (minFocus != null) minFocusDistance = minFocus.floatValue();
            final float[] apertures = c.get(
                    CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES);
            lensAperture = apertures != null && apertures.length > 0
                    ? apertures[0] : 0f;
        } catch (Throwable ignored) {
            // Caps stay null/false; the buttons hide themselves.
        }
        // Phase 6: CONTROL_ZOOM_RATIO_RANGE is an API 30+ key. It used
        // to be read inside the big try above, so a throw there (a HAL
        // that rejects the key below API 30) also dropped the manual
        // focus read that follows it. Read it in its own version-gated
        // block, after the caps: no range, no lens switching, and the
        // minFocus value survives regardless.
        if (android.os.Build.VERSION.SDK_INT
                >= android.os.Build.VERSION_CODES.R
                && manager != null && cameraId != null) {
            try {
                final CameraCharacteristics c2 =
                        manager.getCameraCharacteristics(cameraId);
                zoomRatioRange =
                        c2.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
            } catch (Throwable ignored) {
                zoomRatioRange = null;
            }
        }
        if (!hasFlash && capsFacing != null
                && capsFacing == CameraCharacteristics.LENS_FACING_BACK) {
            // A logical multi-camera sometimes reports no flash while
            // one of its physical lenses has one; scan the rear
            // cameras before concluding there is no flash (build #36:
            // the flash button silently did nothing). Rear only: a
            // front camera must not inherit the rear flash -- its
            // flash choice drives the screen fill light instead.
            hasFlash = anyRearCameraHasFlash(manager);
        }
    }

    /** True when any rear camera reports a flash. Each camera is read
     *  in its own try, so one bad characteristic cannot hide the rest. */
    private boolean anyRearCameraHasFlash(CameraManager manager) {
        if (manager == null) return false;
        try {
            for (String id : manager.getCameraIdList()) {
                try {
                    final CameraCharacteristics c =
                            manager.getCameraCharacteristics(id);
                    final Integer facing =
                            c.get(CameraCharacteristics.LENS_FACING);
                    if (facing == null
                            || facing != CameraCharacteristics.LENS_FACING_BACK) continue;
                    final Boolean flash =
                            c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                    if (flash != null && flash) return true;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** The minimum focus distance (diopters) of the lens behind the
     *  current zoom ratio, or <= 0 when that lens cannot focus
     *  manually. Prefers the per-ratio value; falls back to the
     *  logical camera's value when the ratio table is unavailable. */
    private float currentMinFocus() {
        // Front camera: its own minimum focus distance from readCaps
        // (<= 0 on the usual fixed-focus front lens, which disables
        // MF gracefully). The rear per-ratio table does not apply.
        if (frontFacing) return minFocusDistance;
        if (zoomMinFocus != null && zoomRatios != null) {
            // Phase 6: the clamped value (see syncAllControls) -- a
            // legacy stored ratio the table no longer has must still
            // resolve to the lens that is actually behind the shot.
            final float stored = clampZoom(CameraSettings.getZoomRatio(this));
            for (int i = 0; i < zoomRatios.length
                    && i < zoomMinFocus.length; i++) {
                if (Math.abs(zoomRatios[i] - stored) < 0.05f) {
                    return zoomMinFocus[i];
                }
            }
        }
        return minFocusDistance;
    }

    /** True when the lens behind the current zoom can focus manually. */
    private boolean canManualFocus() {
        return currentMinFocus() > 0f;
    }

    /** True when the camera reports the given AF mode. CONTROL_AF_MODE_OFF
     *  is always available; AUTO and CONTINUOUS_PICTURE are not
     *  guaranteed on every device. Phase 6 Scheme A: the modes come
     *  from the lens behind the shot, not the logical camera. */
    private boolean afModeAvailable(int mode) {
        final CameraCharacteristics c = lensCharacteristics();
        if (c == null) return false;
        final int[] modes = c.get(
                CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
        return modes != null && containsInt(modes, mode);
    }

    /** The sensor area the preview is currently showing, in
     *  active-array coordinates: the zoom crop when zoomed, the full
     *  active array otherwise. Below 1x the HAL is on the ultra-wide
     *  lens, whose field is wider than the main sensor -- the full
     *  array is the honest approximation there. The tap-focus
     *  rectangle is computed inside this rect. Four-segment design:
     *  the crop is relative to the stored ratio (see
     *  effectiveZoomRatio) inside the logical camera's active array,
     *  so the tap lands on the right sensor. */
    private Rect currentCropRect() {
        if (activeArray == null) return null;
        final float z = effectiveZoomRatio();
        if (zoomRatioRange != null) {
            final float clamped = Math.max(zoomRatioRange.getLower(),
                    Math.min(zoomRatioRange.getUpper(), z));
            if (clamped > 1.01f) {
                final int w = (int) (activeArray.width() / clamped);
                final int h = (int) (activeArray.height() / clamped);
                final int cw = Math.max(2, w & ~1);
                final int ch = Math.max(2, h & ~1);
                final int left = activeArray.left + (activeArray.width() - cw) / 2;
                final int top = activeArray.top + (activeArray.height() - ch) / 2;
                return new Rect(left, top, left + cw, top + ch);
            }
            return new Rect(activeArray);
        }
        if (z > 1.01f) return cropRect(z);
        return new Rect(activeArray);
    }

    /** One place that turns the stored settings into a capture request.
     *  Used by the preview repeating request and by the still capture, so
     *  what the user sees is what the still gets. */
    private void applyCaptureSettings(CaptureRequest.Builder b, boolean forStill) {
        applyCaptureSettings(b, forStill, false);
    }

    /** As above, with forMetering forcing the plain AE-on path (see
     *  remeterExposure): a metering burst must let the HAL meter
     *  freely, never the manual or the capped values. */
    private void applyCaptureSettings(CaptureRequest.Builder b, boolean forStill,
                                      boolean forMetering) {
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
        if (CameraSettings.getFocusMode(this) == CameraSettings.FOCUS_MANUAL
                && currentMinFocus() > 0f) {
            // Manual focus: AF off, the distance comes from the slider.
            // LENS_FOCUS_DISTANCE is clamped to [0, minimumFocusDistance];
            // the slider only ever produces values inside that range, so
            // no HAL can reject it.
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF);
            final float d = Math.max(0f, Math.min(currentMinFocus(),
                    CameraSettings.getFocusDiopters(this)));
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, d);
        } else if (tapFocusRegions != null
                && afModeAvailable(CaptureRequest.CONTROL_AF_MODE_AUTO)) {
            // A tap-focus lock is held: stay in AF_MODE_AUTO on the
            // tapped regions, so the still keeps the tapped focus
            // instead of the continuous AF wandering off it.
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO);
            b.set(CaptureRequest.CONTROL_AF_REGIONS, tapFocusRegions);
            b.set(CaptureRequest.CONTROL_AE_REGIONS, tapFocusRegions);
        } else {
            final int af = continuousPictureAfMode();
            if (af >= 0) {
                b.set(CaptureRequest.CONTROL_AF_MODE, af);
            } else {
                // No continuous or auto AF on this lens (the usual
                // fixed-focus front camera): say OFF explicitly
                // instead of inheriting the template's AF mode,
                // which this HAL may not offer at all.
                b.set(CaptureRequest.CONTROL_AF_MODE,
                        CameraMetadata.CONTROL_AF_MODE_OFF);
            }
        }
        if (forStill && fallbackStillNoZoom) {
            // (A RAW still carries the same zoom control as a JPEG
            // one: the multi-resolution reader / identical-sensor
            // HAL delivers the active lens's RAW, and a HAL that
            // refuses zoomed RAW falls back to a zoomed JPEG on
            // the same session -- see tryRawToJpegFallback. The
            // DNG keeps the full sensor frame; the zoom framing
            // is written as its default crop in writeDng.)
            // Phase 6: the fallback still shoots at 1x with no zoom
            // control at all -- the HAL refused the full-size still,
            // and the size and the lens switch are both suspects.
        } else if (frontFacing) {
            // Front camera: a single lens at its native ratio -- no
            // zoom control at all, so a front HAL whose zoom range
            // starts above 1x cannot crop the selfie unasked.
        } else if (zoomRatioRange != null) {
            // API 30+: let the HAL do the zoom, including below 1x --
            // it switches to the ultra-wide physical lens itself. A crop
            // region can only zoom in, never out, so it is not set here.
            // Four-segment design: no session is ever routed, so the
            // effective ratio is always the stored ratio (see
            // effectiveZoomRatio); the HAL decides which physical lens
            // takes the shot, and a 3x the HAL will not switch for is
            // simply a main-camera digital zoom.
            final float z = effectiveZoomRatio();
            final float clamped = Math.max(zoomRatioRange.getLower(),
                    Math.min(zoomRatioRange.getUpper(), z));
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, clamped);
        } else if (effectiveZoomRatio() > 1.01f && activeArray != null) {
            b.set(CaptureRequest.SCALER_CROP_REGION,
                    cropRect(effectiveZoomRatio()));
        }
        final long shutterNs = CameraSettings.getShutterNs(this);
        final int iso = CameraSettings.getIso(this);
        final boolean manual = !forMetering && manualSensor
                && (shutterNs != CameraSettings.SHUTTER_AUTO
                || iso != CameraSettings.ISO_AUTO);
        // Capped auto exposure (see cappedAutoExposure): in the dark
        // the preview and the still both take it at the same
        // exposure value, so the viewfinder brightness matches the
        // still -- the still with the low ISO and long shutter, the
        // preview at 1/30 s with the ISO raised to match, because a
        // 1/4 s preview is a slideshow. A metering burst
        // (forMetering) never takes it: the HAL has to meter freely
        // there.
        final long[] capped = !manual && !forMetering
                ? cappedAutoExposure(forStill) : null;
        if (manual) {
            // Manual exposure: AE off, both halves sent explicitly. The
            // flash used to be an AE feature and stayed off here; now a
            // still takes FLASH_MODE_TORCH, which does not depend on AE:
            // the LED is on for this still request only, never for the
            // preview. AUTO fires like ON here -- there is no metering
            // to decide with, and OFF still means off.
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF);
            // Clamp to THIS camera's ranges: a stored manual value
            // the rear sensor accepts can sit outside the front
            // sensor's range, and an out-of-range sensitivity or
            // exposure time is a rejected request on some HALs.
            long exposure = shutterNs != CameraSettings.SHUTTER_AUTO
                    ? shutterNs : CameraSettings.DEFAULT_MANUAL_EXPOSURE_NS;
            if (exposureRange != null) {
                exposure = Math.max(exposureRange.getLower(),
                        Math.min(exposureRange.getUpper(), exposure));
            }
            int sensitivity = iso != CameraSettings.ISO_AUTO
                    ? iso : CameraSettings.DEFAULT_MANUAL_ISO;
            if (isoRange != null) {
                sensitivity = Math.max(isoRange.getLower(),
                        Math.min(isoRange.getUpper(), sensitivity));
            }
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposure);
            b.set(CaptureRequest.SENSOR_SENSITIVITY, sensitivity);
            b.set(CaptureRequest.SENSOR_FRAME_DURATION,
                    Math.max(exposure, minFrameDurationNs));
            if (forStill && hasFlash) {
                final int flash = CameraSettings.getFlash(this);
                if (flash == CameraSettings.FLASH_ON
                        || flash == CameraSettings.FLASH_AUTO) {
                    b.set(CaptureRequest.FLASH_MODE,
                            CameraMetadata.FLASH_MODE_TORCH);
                }
            }
        } else if (capped != null) {
            // Dark scene, auto exposure: the HAL would push ISO past
            // 800 to hold the shutter, so take this request with the
            // capped ISO and the slowed shutter instead (see
            // cappedAutoExposure). AE is off for this request; the
            // preview keeps its metering fresh with a re-meter burst
            // (see remeterExposure), the still just takes the same
            // values the preview is showing.
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF);
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, capped[1]);
            b.set(CaptureRequest.SENSOR_SENSITIVITY, (int) capped[0]);
            b.set(CaptureRequest.SENSOR_FRAME_DURATION,
                    Math.max(capped[1], minFrameDurationNs));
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
            // The tap-focus lock already set the AE regions above; the
            // metering mode must not overwrite them.
            if (canMeterRegions && activeArray != null
                    && tapFocusRegions == null) {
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

    /** Only intervene when the HAL metered past this ISO. Below it the
     *  HAL's own choice is already clean enough to leave alone. */
    private static final int DARK_ISO_TRIGGER = 800;
    /** Handheld ceiling for the capped exposure: longer than this, shake
     *  costs more than the noise it saves. */
    private static final long DARK_MAX_SHUTTER_NS = 250_000_000L;
    /** Preview ceiling for the capped exposure: the still may run
     *  1/4 s, but a preview frame that long is a 4 fps slideshow --
     *  and it engages indoors, not just in the dark, whenever the
     *  HAL meters past ISO 800 (e.g. ISO 859 at 1/50 s capped to
     *  ~ISO 70 at 1/4 s). The preview instead holds the same
     *  exposure value at 1/30 s with the ISO raised to match:
     *  identical brightness, noisier than the still will be, but
     *  the viewfinder stays fluid. The still keeps the full cap. */
    private static final long DARK_PREVIEW_MAX_SHUTTER_NS = 33_333_333L;
    /** Re-meter interval while the preview runs the capped exposure:
     *  the HAL only meters while AE is on, so a short AE-on burst is
     *  issued every few seconds to refresh the metered values (see
     *  remeterExposure). 4 s keeps the viewfinder's capped exposure
     *  fresh across a pan without flashing constantly. */
    private static final long REMETER_INTERVAL_MS = 4000L;
    /** Frames in one re-meter burst: enough for the HAL's AE to settle
     *  after being off (the last frame's metering is read). */
    private static final int REMETER_BURST_FRAMES = 3;

    /** The max ISO the capped strategy may use: the user's setting,
     *  never above what this sensor can do. A stored value above the
     *  sensor's range (the default 6400 on a sensor that tops out
     *  lower) is clamped here, so SENSOR_SENSITIVITY is never sent a
     *  value the sensor rejects. */
    private int effectiveMaxIso() {
        final int user = CameraSettings.getMaxIso(this);
        return isoRange != null ? Math.min(user, isoRange.getUpper()) : user;
    }

    /** The capped auto exposure for a dark scene, as {iso, shutterNs},
     *  or null when it does not apply. Auto exposure with the flash off
     *  only: with a flash the AE flash metering owns the exposure, and
     *  in manual mode the user's own ISO/shutter win. The strategy is
     *  ISO-capped first, shutter second:
     *  <ul>
     *    <li>take the lowest ISO that keeps the shutter at or under
     *        1/4 s, preserving the metered exposure value exactly
     *        (iso x time is constant) -- so the frame is no darker
     *        than what the HAL metered, just cleaner;</li>
     *    <li>never raise the ISO past the max ISO to hold the shutter:
     *        when the scene needs more than the cap at 1/4 s, the ISO
     *        stops at the cap and the shutter stops at 1/4 s;</li>
     *    <li>past that point the frame is deliberately underexposed
     *        rather than noisier or shakier. That is the "accept a
     *        dark frame" decision: never raise the ISO past the cap,
     *        never slow the shutter past the 1/4 s handheld floor.</li>
     *  </ul>
     *  The same exposure value drives the preview and the still
     *  (see applyCaptureSettings); only the ISO/shutter split
     *  differs (preview shutter capped at 1/30 s). The metered ISO
     *  and exposure time come
     *  from the last AE-on preview frame (see previewCaptureCallback);
     *  before the first frame there is nothing to cap from. The
     *  metered exposure already carries the user's EV compensation
     *  and metering regions (the HAL metered with them set), so the
     *  capped values honour them without re-applying them here.
     *  Returns null when the override would change nothing. */
    private long[] cappedAutoExposure(boolean forStill) {
        // Under the screen fill light the HAL must meter freely:
        // capped values metered in the dark would blow out the lit
        // front still. The preview re-issues AE-on when the fill
        // rises (see takePicture), and the still inherits it.
        if (screenFillActive) return null;
        if (lastMeteredIso <= DARK_ISO_TRIGGER || lastMeteredExposureNs <= 0) {
            return null;
        }
        final int flash = hasFlash ? CameraSettings.getFlash(this) : CameraSettings.FLASH_OFF;
        if (flash != CameraSettings.FLASH_OFF) return null;
        final long minIso = isoRange != null
                ? Math.max(1, isoRange.getLower()) : 50;
        // The user's max ISO is a still-quality choice; the preview
        // may exceed it (up to the sensor's own ceiling) to hold
        // 1/30 s at the same brightness instead of going dark.
        final int maxIso = forStill ? effectiveMaxIso()
                : (isoRange != null ? isoRange.getUpper()
                        : effectiveMaxIso());
        final long shutterLimit = forStill ? DARK_MAX_SHUTTER_NS
                : DARK_PREVIEW_MAX_SHUTTER_NS;
        final double needed = (double) lastMeteredIso * lastMeteredExposureNs
                / shutterLimit;
        long iso = (long) Math.ceil(needed);
        iso = Math.max(minIso, Math.min(iso, maxIso));
        // Nothing to gain: the HAL's own choice is already at or
        // under the cap. Returning null keeps AE on, so the HAL
        // meters continuously and no re-meter burst is needed.
        if (iso >= lastMeteredIso) return null;
        long shutter = (long) (lastMeteredIso * (double) lastMeteredExposureNs / iso);
        long shutterCap = shutterLimit;
        if (exposureRange != null) {
            shutterCap = Math.min(shutterCap, exposureRange.getUpper());
            shutter = Math.max(exposureRange.getLower(), shutter);
        }
        if (shutter > shutterCap) shutter = shutterCap;
        if (shutter <= 0) return null;
        return new long[]{iso, shutter};
    }

    /** Force the next preview frame to re-meter, instead of waiting
     *  out the re-meter interval (see remeterExposure). Called when a
     *  setting that changes the metered exposure changes -- EV, flash,
     *  metering mode, max ISO -- and when tap-focus starts, so
     *  the capped preview re-exposes within one frame of the change
     *  rather than up to 4 s later. Safe from any thread (volatile
     *  write; the preview callback reads it on the camera thread). */
    private void invalidateMetering() {
        lastRemeterAtMs = 0L;
    }

    /** Re-meter the scene while the preview runs the capped exposure.
     *  The HAL only meters while AE is on, and the capped preview
     *  runs with AE off -- so without this the metered values freeze
     *  at whatever the scene was when the cap first engaged, and a
     *  pan in the dark would keep the old exposure. This issues a
     *  short burst of plain AE-on preview frames (never the capped
     *  values: applyCaptureSettings with forMetering forces the AE-on
     *  path), reads the HAL's fresh metering from each frame -- the
     *  last one wins, it is the most settled -- and then re-issues
     *  the repeating preview, which recomputes the capped values
     *  from the fresh metering. The burst is ~3 frames (~100 ms) of
     *  brighter, noisier preview every few seconds in the dark; in
     *  bright scenes the preview already runs AE-on and this never
     *  runs. Runs on the camera handler thread (called from
     *  previewCaptureCallback). A session rebuild in flight makes the
     *  burst stale (see sessionGeneration): its results are dropped
     *  and the repeating preview is left alone. On abort or failure
     *  the flag clears and the timestamp stamps anyway, so a bad
     *  burst cannot spin a tight retry loop -- the next attempt waits
     *  for the next interval. */
    private void remeterExposure() {
        final CameraCaptureSession session = captureSession;
        final CameraDevice device = cameraDevice;
        final Surface surface = previewSurface;
        if (session == null || device == null || surface == null) return;
        if (remeterInFlight) return;
        remeterInFlight = true;
        final int generation = sessionGeneration;
        try {
            final List<CaptureRequest> requests = new ArrayList<>(REMETER_BURST_FRAMES);
            for (int i = 0; i < REMETER_BURST_FRAMES; i++) {
                final CaptureRequest.Builder b = device.createCaptureRequest(
                        CameraDevice.TEMPLATE_PREVIEW);
                b.addTarget(surface);
                applyCaptureSettings(b, false, true);
                requests.add(b.build());
            }
            session.captureBurst(requests, new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureCompleted(CameraCaptureSession s,
                                               CaptureRequest request,
                                               TotalCaptureResult result) {
                    if (generation != sessionGeneration) return;
                    final Integer iso = result.get(CaptureResult.SENSOR_SENSITIVITY);
                    final Long exp = result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
                    if (iso != null && iso.intValue() > 0) lastMeteredIso = iso.intValue();
                    if (exp != null && exp.longValue() > 0) {
                        lastMeteredExposureNs = exp.longValue();
                    }
                }

                @Override
                public void onCaptureSequenceCompleted(CameraCaptureSession s,
                                                       int sequenceId, long frameNumber) {
                    remeterInFlight = false;
                    lastRemeterAtMs = System.currentTimeMillis();
                    if (generation == sessionGeneration) refreshPreview();
                }

                @Override
                public void onCaptureSequenceAborted(CameraCaptureSession s,
                                                     int sequenceId) {
                    remeterInFlight = false;
                    lastRemeterAtMs = System.currentTimeMillis();
                }
            }, cameraHandler);
        } catch (Throwable ignored) {
            // A closed session (closeCamera raced this burst) throws
            // IllegalStateException rather than CameraAccessException;
            // either way the burst is dead -- clear the flag and stamp
            // the time so the next attempt waits for the next interval.
            remeterInFlight = false;
            lastRemeterAtMs = System.currentTimeMillis();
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

    // ------------------------------------------------------------------
    // Tap-to-focus + manual focus.
    // ------------------------------------------------------------------

    /** The viewfinder's touch filter: returns true only for a tap (a
     *  quick down/up within 8dp), so drags and long presses reach
     *  nothing else either -- this page has no other viewfinder
     *  gesture. Attached to the viewfinder screen in buildUi. */
    private boolean onViewfinderTouch(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                tapDownX = e.getX();
                tapDownY = e.getY();
                tapDownMs = System.currentTimeMillis();
                return true;
            case MotionEvent.ACTION_UP: {
                final float dx = e.getX() - tapDownX;
                final float dy = e.getY() - tapDownY;
                final long dt = System.currentTimeMillis() - tapDownMs;
                if (Math.hypot(dx, dy) <= dp(8) && dt <= 500) {
                    onViewfinderTap(e.getX(), e.getY());
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                return true;
            default:
                return false;
        }
    }

    /** A tap on the viewfinder: focus + meter there. In MF mode the
     *  tap first switches back to AF, then focuses. A tap before the
     *  camera is ready is ignored, never toasted. */
    private void onViewfinderTap(float x, float y) {
        if (captureSession == null || cameraDevice == null
                || previewSurface == null || activeArray == null
                || previewSize == null || previewView == null) return;
        if (CameraSettings.getFocusMode(this) == CameraSettings.FOCUS_MANUAL
                && canManualFocus()) {
            // MF is in effect on this lens: the tap returns to AF.
            // On a fixed-focus front lens the stored MF is inert
            // (see syncFocusControls) and must not be rewritten --
            // flipping back to the rear restores it.
            setFocusMode(CameraSettings.FOCUS_AUTO);
            Toast.makeText(getApplicationContext(), "已切回自动对焦",
                    Toast.LENGTH_SHORT).show();
        }
        if (!afModeAvailable(CaptureRequest.CONTROL_AF_MODE_AUTO)) {
            Toast.makeText(getApplicationContext(), "这台设备不支持点按对焦",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        final MeteringRectangle[] regions = focusRectForTap(x, y);
        if (regions == null) return;
        if (overlayView != null) overlayView.showFocusBox(x, y);
        triggerTapFocus(regions);
    }

    /** The AF/AE metering rectangle for a viewfinder tap, in
     *  active-array coordinates. The tap point is taken as a fraction
     *  of the view (the viewfinder fills the view, no letterbox),
     *  rotated back to sensor fractions by previewRotationDeg() -- the
     *  same clockwise angle the preview transform uses -- then mapped
     *  into the sensor area the preview is actually showing (the
     *  current zoom crop), so the box lands on what the user tapped
     *  at any zoom or rotation. The rectangle is a 10% square of the
     *  shown area at full weight, clamped inside it. The transform
     *  itself is not inverted: in portrait it is the identity matrix
     *  and the base fit is internal to TextureView, so the fraction +
     *  rotation mapping is the deterministic one. */
    private MeteringRectangle[] focusRectForTap(float x, float y) {
        final Rect crop = currentCropRect();
        if (crop == null || crop.width() <= 0 || crop.height() <= 0) return null;
        float fx = Math.max(0f, Math.min(1f,
                x / Math.max(1, previewView.getWidth())));
        final float fy = Math.max(0f, Math.min(1f,
                y / Math.max(1, previewView.getHeight())));
        // The front preview is mirrored (see
        // configurePreviewTransform): what the user taps on the
        // left of the glass is on the sensor's right, so the tap
        // fraction inverts before the rotation mapping.
        if (frontFacing) fx = 1f - fx;
        final int rot = previewRotationDeg();
        final float sfx;
        final float sfy;
        if (rot == 90) {
            sfx = fy;
            sfy = 1f - fx;
        } else if (rot == 180) {
            sfx = 1f - fx;
            sfy = 1f - fy;
        } else if (rot == 270) {
            sfx = 1f - fy;
            sfy = fx;
        } else {
            sfx = fx;
            sfy = fy;
        }
        final int side = (int) (Math.min(crop.width(), crop.height()) * 0.10f);
        final int half = Math.max(2, side / 2);
        int cx = crop.left + (int) (sfx * crop.width());
        int cy = crop.top + (int) (sfy * crop.height());
        cx = Math.max(crop.left + half, Math.min(crop.right - half, cx));
        cy = Math.max(crop.top + half, Math.min(crop.bottom - half, cy));
        final Rect r = new Rect(cx - half, cy - half, cx + half, cy + half);
        return new MeteringRectangle[]{
                new MeteringRectangle(r, 1000)};
    }

    /** Fire a one-shot AF trigger on the tapped regions (the
     *  Camera2Basic lockFocus sequence): AF_MODE_AUTO + the regions
     *  on the preview builder, AF_TRIGGER_START, one capture. The
     *  repeating request's callback watches the AF state and finishes
     *  the lock. A newer tap cancels the older one via the
     *  generation. */
    private void triggerTapFocus(MeteringRectangle[] regions) {
        final CameraCaptureSession session = captureSession;
        final CameraDevice device = cameraDevice;
        if (session == null || device == null || previewSurface == null) return;
        // The tap moves the AE regions, so the capped exposure's
        // metering is stale from here on: re-meter within one frame.
        invalidateMetering();
        final int generation = ++focusTapGeneration;
        focusTapInFlight = true;
        focusTapRegions = regions;
        focusTriggerAtMs = System.currentTimeMillis();
        try {
            final CaptureRequest.Builder b = device.createCaptureRequest(
                    CameraDevice.TEMPLATE_PREVIEW);
            b.addTarget(previewSurface);
            applyCaptureSettings(b, false);
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO);
            b.set(CaptureRequest.CONTROL_AF_REGIONS, regions);
            b.set(CaptureRequest.CONTROL_AE_REGIONS, regions);
            b.set(CaptureRequest.CONTROL_AF_TRIGGER,
                    CameraMetadata.CONTROL_AF_TRIGGER_START);
            session.capture(b.build(), null, cameraHandler);
        } catch (Throwable ignored) {
            focusTapInFlight = false;
            focusTapRegions = null;
            if (overlayView != null) overlayView.hideFocusBox();
            return;
        }
        // No AF result within 2.5 s (a HAL that never reports a lock):
        // give up the trigger, show the miss, and go back to
        // continuous AF.
        if (cameraHandler != null) {
            cameraHandler.postDelayed(() -> {
                if (focusTapInFlight && focusTapGeneration == generation) {
                    finishTapFocus(false);
                }
            }, 2500);
        }
    }

    /** The repeating-request callback: watches the AF state while a
     *  tap-focus trigger is in flight. Attached in startPreview and
     *  refreshPreview (replacing the previous null callback). Cheap by
     *  design: it returns at once unless a tap-focus is waiting.
     *  Runs on the camera handler thread; the finish path only touches
     *  the overlay through its thread-safe methods. */
    private final CameraCaptureSession.CaptureCallback previewCaptureCallback =
            new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureCompleted(CameraCaptureSession session,
                                               CaptureRequest request,
                                               TotalCaptureResult result) {
                    // Metering only from AE-on frames. A manual (capped)
                    // preview frame just echoes the ISO/shutter the app
                    // set; feeding those back as "metered" would freeze
                    // the capped values at themselves and the exposure
                    // would go stale after a pan in the dark. AE-on
                    // frames are the HAL's own metering, so only they
                    // refresh lastMeteredIso/lastMeteredExposureNs.
                    // (CaptureRequest.get with the key the builder set
                    // is the reliable read here: the result's
                    // CONTROL_AE_MODE is absent on some HALs.) Read on
                    // every frame, not only during tap-focus: the
                    // metering is the point here.
                    final Integer aeMode = request.get(
                            CaptureRequest.CONTROL_AE_MODE);
                    if (aeMode == null
                            || aeMode.intValue() != CameraMetadata.CONTROL_AE_MODE_OFF) {
                        final Integer meteredIso =
                                result.get(CaptureResult.SENSOR_SENSITIVITY);
                        final Long meteredExposure =
                                result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
                        if (meteredIso != null
                                && meteredIso.intValue()
                                        != lastMeteredIso) {
                            lastMeteredIso = meteredIso;
                            if (retroLayout) {
                                mainHandler.post(
                                        CameraActivity.this
                                                ::refreshRetroHud);
                            }
                        }
                        if (meteredExposure != null) {
                            lastMeteredExposureNs = meteredExposure;
                        }
                    }
                    // While the preview runs the capped exposure the HAL
                    // stops metering, so the values above freeze; a
                    // short AE-on burst every few seconds re-meters the
                    // scene (see remeterExposure). A still in flight,
                    // an in-flight burst, or tap-focus owns the session
                    // meanwhile, so this never stacks on them.
                    if (cappedPreviewActive && !remeterInFlight && !focusTapInFlight
                            && System.currentTimeMillis() - lastRemeterAtMs
                                    >= REMETER_INTERVAL_MS
                            // Never burst mid lens-switch: the AE-on
                            // frames would land while the HAL is
                            // still swapping physical lenses, which
                            // is exactly when they blow out and the
                            // preview stutters. The capped values
                            // hold for the extra fraction of a second.
                            && System.currentTimeMillis()
                                    - lastZoomSwitchAtMs >= 700L) {
                        remeterExposure();
                    }
                    // Phase 6 lens diagnosis: one line per zoom change
                    // (the flag is set by setZoomRatio, and once at
                    // start for the initial lens) -- the segment, the
                    // physical lens it should be, and the one the HAL
                    // is actually using. A "无此key" here is itself H1
                    // evidence: the session is not a logical camera's.
                    if (lensDiagPendingZoom) {
                        lensDiagPendingZoom = false;
                        lensDiag("switch zoom=" + lensDiagZoomLabel(zoomFactor)
                                + " ratio=" + zoomFactor
                                + " target=" + lensDiagTargetId(zoomFactor)
                                + " active=" + lensDiagActiveId(result));
                    }
                    if (!focusTapInFlight) return;
                    // The trigger needs a frame or two to take effect; a
                    // lock observed sooner is the stale state of the
                    // previous lock, not this tap's result.
                    if (System.currentTimeMillis() - focusTriggerAtMs < 200) return;
                    final Integer state = result.get(
                            CaptureResult.CONTROL_AF_STATE);
                    if (state == null) return;
                    if (state == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED
                            || state == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED) {
                        finishTapFocus(state
                                == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED);
                    }
                }
            };

    /** Finish a tap-focus: keep the tapped regions as the lock when it
     *  locked (the still and preview keep AF_MODE_AUTO on them), drop
     *  them when it missed. Cancels the trigger so the next tap can
     *  fire one, and shows the result in the focus box. */
    private void finishTapFocus(boolean locked) {
        if (!focusTapInFlight) return;
        focusTapInFlight = false;
        tapFocusRegions = locked ? focusTapRegions : null;
        focusTapRegions = null;
        cancelAfTrigger();
        if (overlayView != null) overlayView.setFocusLocked(locked);
    }

    /** Cancel a fired AF trigger (a trigger left in START blocks the
     *  next one), then re-issue the preview repeating request. Runs on
     *  the camera handler thread when one exists. */
    private void cancelAfTrigger() {
        final Runnable cancel = () -> {
            try {
                final CameraCaptureSession session = captureSession;
                if (session == null || cameraDevice == null
                        || previewSurface == null) return;
                final CaptureRequest.Builder b = cameraDevice.createCaptureRequest(
                        CameraDevice.TEMPLATE_PREVIEW);
                b.addTarget(previewSurface);
                applyCaptureSettings(b, false);
                b.set(CaptureRequest.CONTROL_AF_TRIGGER,
                        CameraMetadata.CONTROL_AF_TRIGGER_CANCEL);
                session.capture(b.build(), null, cameraHandler);
            } catch (Throwable ignored) {
            }
            refreshPreview();
        };
        if (cameraHandler != null) cameraHandler.post(cancel);
        else cancel.run();
    }

    /** Switch AF/MF. Entering MF needs a lens that can focus manually;
     *  otherwise the switch is refused with a toast and AF stays.
     *  Leaving MF clears any tap-focus lock (the lock is an AF
     *  concept). */
    private void setFocusMode(int mode) {
        if (mode == CameraSettings.FOCUS_MANUAL && !canManualFocus()) {
            Toast.makeText(getApplicationContext(), "这个镜头不支持手动对焦",
                    Toast.LENGTH_SHORT).show();
            syncAllControls();
            return;
        }
        CameraSettings.setFocusMode(this, mode);
        if (mode == CameraSettings.FOCUS_MANUAL) {
            tapFocusRegions = null;
            focusTapRegions = null;
            focusTapInFlight = false;
            if (overlayView != null) overlayView.hideFocusBox();
        }
        buzz(15);
        syncAllControls();
        refreshPreview();
    }

    private void toggleFocusMode() {
        final boolean mf = CameraSettings.getFocusMode(this)
                == CameraSettings.FOCUS_MANUAL;
        setFocusMode(mf ? CameraSettings.FOCUS_AUTO : CameraSettings.FOCUS_MANUAL);
    }

    /** The manual-focus distance from the slider, clamped to the
     *  current lens's range and applied to the preview at once. */
    private void setFocusDiopters(float diopters) {
        final float max = currentMinFocus();
        if (max <= 0f) return;
        final float clamped = Math.max(0f, Math.min(max, diopters));
        CameraSettings.setFocusDiopters(this, clamped);
        if (mfDistanceLabel != null) {
            mfDistanceLabel.setText(
                    CameraSettings.focusDistanceLabel(clamped));
        }
        refreshPreview();
    }

    /** The AF/MF toggle + MF slider row, from the stored mode and the
     *  current lens's MF support. Called from syncAllControls, so
     *  every zoom/lens change re-evaluates it. */
    private void syncFocusControls() {
        if (focusButton == null || mfRow == null || mfSlider == null) return;
        final boolean mfSupported = canManualFocus();
        final boolean mf = CameraSettings.getFocusMode(this)
                == CameraSettings.FOCUS_MANUAL;
        // A lens change can strand MF on a fixed-focus lens: fall back
        // to AF (with a toast) instead of offering a dead slider. The
        // pref is written directly, not through setFocusMode, so this
        // does not recurse into syncAllControls. Front camera
        // exception: the stored MF belongs to the rear lens and is
        // restored on flip-back, so here it is only inert -- the
        // button and slider hide, the pref is not rewritten, and no
        // toast nags on every flip.
        if (mf && !mfSupported && !frontFacing) {
            CameraSettings.setFocusMode(this, CameraSettings.FOCUS_AUTO);
            tapFocusRegions = null;
            Toast.makeText(getApplicationContext(),
                    "这个镜头不支持手动对焦，已切回自动对焦",
                    Toast.LENGTH_SHORT).show();
            refreshPreview();
        }
        final boolean isMf = mfSupported
                && CameraSettings.getFocusMode(this)
                == CameraSettings.FOCUS_MANUAL;
        focusButton.setVisibility(mfSupported ? View.VISIBLE : View.GONE);
        focusButton.setText(isMf ? "MF" : "AF");
        if (theme.console2001) {
            // MF selected = selected fill; AF = metal.
            focusButton.setBackground(retroDrawable(
                    isMf ? Console2001Drawable.SELECTED
                            : Console2001Drawable.METAL, 8f));
            focusButton.setTextColor(isMf
                    ? theme.retroSelectedText() : theme.retroEngraved());
            if (isMf) {
                focusButton.setShadowLayer(dp(4f), 0f, 0f,
                        theme.retroWayfinding());
            } else {
                focusButton.setShadowLayer(0f, 0f, 0f, 0);
            }
        } else {
            final GradientDrawable bg = new GradientDrawable();
            if (isMf) {
                bg.setColor(theme.primaryContainer);
                focusButton.setTextColor(theme.onPrimaryContainer);
            } else {
                bg.setColor(theme.surfaceContainer);
                focusButton.setTextColor(theme.onSurface);
            }
            bg.setCornerRadius(dp(10));
            focusButton.setBackground(bg);
            focusButton.setShadowLayer(0f, 0f, 0f, 0);
        }
        mfRow.setVisibility(isMf ? View.VISIBLE : View.GONE);
        if (isMf) {
            final float max = currentMinFocus();
            mfSlider.setMinFocus(max);
            mfSlider.setDiopters(CameraSettings.getFocusDiopters(this));
            if (mfDistanceLabel != null) {
                mfDistanceLabel.setText(CameraSettings.focusDistanceLabel(
                        CameraSettings.getFocusDiopters(this)));
            }
        }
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
                    buildPreviewRequest(previewSurface), previewCaptureCallback,
                    cameraHandler);
        } catch (Throwable t) {
            // Phase 6: a failed re-issue used to leave the old repeating
            // request running with no word at all -- the viewfinder sat
            // on the previous zoom while the switch said otherwise. Say
            // so; the still capture applies the same settings, so the
            // photo is still right. The catch stays: a dead session
            // must not take the page down with it.
            runOnUiThread(() -> Toast.makeText(getApplicationContext(),
                    "预览刷新失败，画面可能停在上一档。",
                    Toast.LENGTH_SHORT).show());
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
        playShutterSound();
    }

    /** Phase 4: load the three CC0 mechanical shutter sounds into a
     *  SoundPool on the media stream (so they follow the media volume
     *  and route to headphones/Bluetooth, like the synthesized click
     *  below). The files live in res/raw/ and are resolved by name:
     *  this build does not generate R.java, so there is no R.raw to
     *  reference. A file that fails to resolve (id 0) falls back to
     *  the synthesized click at play time. */
    private void initSoundPool() {
        try {
            final android.media.AudioAttributes attrs =
                    new android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes
                                    .CONTENT_TYPE_SONIFICATION)
                            .build();
            soundPool = new android.media.SoundPool.Builder()
                    .setAudioAttributes(attrs)
                    .setMaxStreams(2)
                    .build();
            shutterSoundIds =
                    new int[CameraSettings.SHUTTER_TIMBRE_FILES.length];
            for (int i = 0; i < CameraSettings.SHUTTER_TIMBRE_FILES.length;
                    i++) {
                final int resId = getResources().getIdentifier(
                        CameraSettings.SHUTTER_TIMBRE_FILES[i], "raw",
                        getPackageName());
                shutterSoundIds[i] = resId == 0 ? 0
                        : soundPool.load(this, resId, 1);
            }
        } catch (Throwable ignored) {
            soundPool = null;
            shutterSoundIds = null;
        }
    }

    /** Play the selected mechanical shutter sound (or the synthesized
     *  click when the sound is off in settings, the pool is down, or
     *  the file failed to load). SoundPool is low-latency and can
     *  overlap, so burst shots stay responsive. */
    private void playShutterSound() {
        if (!CameraSettings.getShutterSound(this)) return;
        final int timbre = CameraSettings.getShutterTimbre(this);
        if (soundPool != null && shutterSoundIds != null
                && timbre >= 0 && timbre < shutterSoundIds.length
                && shutterSoundIds[timbre] != 0) {
            try {
                soundPool.play(shutterSoundIds[timbre], 1f, 1f, 1, 0, 1f);
                return;
            } catch (Throwable ignored) {
            }
        }
        playClick();
    }

    /** Pick a shutter timbre from the settings sheet and play it once
     *  as a preview. */
    private void setShutterTimbre(int timbre) {
        CameraSettings.setShutterTimbre(this, timbre);
        buzz(15);
        playShutterSound();
        syncSettingsSheet();
    }

    /** A shutter click synthesized in code, played on the media stream.
     *  MediaActionSound was the old path and it was wrong three ways: it
     *  played at a fixed loud volume, ignored the system volume, and
     *  always came out of the speaker -- even with headphones connected.
     *  An AudioTrack with USAGE_MEDIA follows the media volume and
     *  routes to whatever is playing audio (headphones, Bluetooth, or
     *  the speaker), and the click itself is kept quiet (peak 0.5). No
     *  sound file is needed: the click is 70 ms of shaped noise plus a
     *  low thump, built once and cached. */
    private static final int CLICK_SAMPLE_RATE = 44100;
    private static byte[] clickPcm;

    private static synchronized byte[] clickPcm() {
        if (clickPcm != null) return clickPcm;
        final int n = CLICK_SAMPLE_RATE * 70 / 1000;
        final short[] samples = new short[n];
        final java.util.Random rnd = new java.util.Random(1234);
        for (int i = 0; i < n; i++) {
            final double t = (double) i / CLICK_SAMPLE_RATE;
            final double noise = (rnd.nextDouble() * 2.0 - 1.0)
                    * Math.exp(-t / 0.008);
            final double thump = Math.sin(2 * Math.PI * 170 * t)
                    * Math.exp(-t / 0.02) * 0.6;
            double v = (noise * 0.7 + thump * 0.5) * 0.5;
            if (v > 1) v = 1;
            if (v < -1) v = -1;
            samples[i] = (short) (v * 32767);
        }
        final byte[] pcm = new byte[n * 2];
        for (int i = 0; i < n; i++) {
            pcm[i * 2] = (byte) (samples[i] & 0xff);
            pcm[i * 2 + 1] = (byte) ((samples[i] >> 8) & 0xff);
        }
        clickPcm = pcm;
        return pcm;
    }

    private void playClick() {
        try {
            final byte[] pcm = clickPcm();
            final android.media.AudioAttributes attrs =
                    new android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes
                                    .CONTENT_TYPE_SONIFICATION)
                            .build();
            final android.media.AudioFormat fmt =
                    new android.media.AudioFormat.Builder()
                            .setSampleRate(CLICK_SAMPLE_RATE)
                            .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                            .build();
            final android.media.AudioTrack track =
                    new android.media.AudioTrack(attrs, fmt, pcm.length,
                            android.media.AudioTrack.MODE_STATIC, 0);
            track.write(pcm, 0, pcm.length);
            track.play();
            // The click is 70 ms; release the track shortly after it
            // has finished, on the main thread, so nothing leaks even
            // if playback is interrupted.
            new android.os.Handler(android.os.Looper.getMainLooper())
                    .postDelayed(track::release, 250);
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

    // ------------------------------------------------------------------
    // Phase 6 Scheme A: per-lens characteristics.
    // ------------------------------------------------------------------

    /** The characteristics of one physical lens of the logical camera.
     *  Reading a physical id needs API 29+ (see resolveZoomLenses); on
     *  API 28 the logical camera's characteristics stand in -- only
     *  the per-lens sizes and caps fall back to the logical camera's,
     *  and the still-size retry (B4) covers a HAL refusal. Never null
     *  while the camera is open (characteristics is set in
     *  startCamera before any lens is resolved). */
    private CameraCharacteristics lensCharacteristicsFor(String physicalId) {
        if (physicalId == null) return characteristics;
        if (android.os.Build.VERSION.SDK_INT
                < android.os.Build.VERSION_CODES.Q) {
            return characteristics;
        }
        try {
            final CameraManager manager = (CameraManager)
                    getSystemService(Context.CAMERA_SERVICE);
            if (manager == null) return characteristics;
            return manager.getCameraCharacteristics(physicalId);
        } catch (Throwable ignored) {
            return characteristics;
        }
    }

    /** Point the per-lens fields at one lens's characteristics (a
     *  directly opened camera's, or the logical camera's -- never null
     *  while the camera is open). The session-level caps (EV range, ISO range, AWB modes, ...) stay
     *  the logical camera's -- the HAL negotiates those on the logical
     *  camera; only the fields that differ per lens follow this one.
     *  A lens without a flash only updates `hasFlash` -- the stored
     *  flash choice is left alone, so switching back to a lens that
     *  does have a flash restores it (the per-lens fallback in
     *  `readCaps` covers the case where no rear lens has one).
     *  Runs on the main thread. */
    private void applyLensCaps(CameraCharacteristics lensChars) {
        activeLensChars = lensChars;
        final Rect array = lensChars.get(
                CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        if (array != null) activeArray = array;
        final Integer sensor = lensChars.get(
                CameraCharacteristics.SENSOR_ORIENTATION);
        if (sensor != null) sensorOrientation = sensor;
        final Boolean flash =
                lensChars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
        hasFlash = flash != null && flash;
    }

    /** The characteristics behind the current shot: the directly
     *  opened lens's, else the logical camera's. The DNG's
     *  static metadata (sensor size, colour filter) must describe the
     *  sensor that actually captured the pixels. */
    private CameraCharacteristics lensCharacteristics() {
        return activeLensChars != null ? activeLensChars : characteristics;
    }

    /** The zoom ratio the capture request actually carries: the stored
     *  ratio relative to the active lens's native focal when a lens is
     *  directly opened (the lens itself is the zoom, so the segment
     *  itself sends 1.0), the stored ratio itself on the logical
     *  camera. */
    private float effectiveZoomRatio() {
        final float nativeRatio = activeSegmentNativeRatio();
        if (nativeRatio <= 0f) return zoomFactor;
        return zoomFactor / nativeRatio;
    }

    /** The native ratio of the lens behind the current shot (the
     *  segment that lens belongs to), or 1 when the logical camera is
     *  behind the shot. Read from the segment -> lens map, not from
     *  the stored ratio -- a stale ratio must not misread the lens. */
    private float activeSegmentNativeRatio() {
        if (directCameraId != null && zoomDirectIds != null
                && zoomRatios != null) {
            for (int i = 0; i < zoomDirectIds.length
                    && i < zoomRatios.length; i++) {
                if (directCameraId.equals(zoomDirectIds[i])) {
                    return zoomRatios[i];
                }
            }
        }
        return 1f;
    }

    /** Build the still readers (and the preview size) from one lens's
     *  stream map. The format follows the lens's RAW support; the
     *  sizes are the lens's own, so a physical stream never asks the
     *  HAL for a size its lens cannot take (see the Stream Replacement
     *  Rule). Returns false when no usable map or still size exists --
     *  the caller reports it. The old readers are closed first (a
     *  reader's size is fixed at creation). */
    private boolean buildStillReaders(CameraCharacteristics lensChars) {
        if (multiRawReader != null) {
            try {
                multiRawReader.close();
            } catch (Throwable ignored) {
            }
            multiRawReader = null;
        }
        if (captureReader != null) {
            try {
                captureReader.close();
            } catch (Throwable ignored) {
            }
            captureReader = null;
        }
        if (jpegReader != null) {
            try {
                jpegReader.close();
            } catch (Throwable ignored) {
            }
            jpegReader = null;
        }
        final StreamConfigurationMap map = lensChars != null
                ? lensChars.get(
                CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                : null;
        if (map == null) return false;
        captureRaw = supportsRaw(lensChars);
        final int format =
                captureRaw ? ImageFormat.RAW_SENSOR : ImageFormat.JPEG;
        final Size captureSize = largestSize(map.getOutputSizes(format));
        if (captureSize == null) return false;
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
        // Multi-resolution RAW (API 31+, rear logical multi-camera
        // only): the capability-gated route to RAW at every focal
        // segment. The map must advertise RAW sizes per physical
        // lens; anything missing or throwing keeps the legacy
        // single-size RAW reader below. No model checks anywhere:
        // a device that exposes it gets it, one that does not
        // keeps today's behaviour plus the zoomed-RAW attempt.
        multiRawReader = null;
        if (captureRaw && !frontFacing && !multiRawDisabled
                && android.os.Build.VERSION.SDK_INT
                >= android.os.Build.VERSION_CODES.S) {
            try {
                final MultiResolutionStreamConfigurationMap multiMap =
                        lensChars.get(CameraCharacteristics
                                .SCALER_MULTI_RESOLUTION_STREAM_CONFIGURATION_MAP);
                final java.util.Collection<MultiResolutionStreamInfo> infos =
                        multiMap != null
                                ? multiMap.getOutputInfo(ImageFormat.RAW_SENSOR)
                                : null;
                if (infos != null && !infos.isEmpty()) {
                    multiRawReader = new MultiResolutionImageReader(
                            infos, ImageFormat.RAW_SENSOR, 2);
                    multiRawReader.setOnImageAvailableListener(
                            readerListener,
                            r -> {
                                final Handler h = cameraHandler;
                                if (h != null) h.post(r); else r.run();
                            });
                    final StringBuilder diag =
                            new StringBuilder("multiRaw infos=[");
                    for (MultiResolutionStreamInfo info : infos) {
                        diag.append(info.getPhysicalCameraId())
                                .append(':').append(info.getWidth())
                                .append('x').append(info.getHeight())
                                .append(' ');
                    }
                    lensDiag(diag.append(']').toString());
                }
            } catch (Throwable t) {
                if (multiRawReader != null) {
                    try { multiRawReader.close(); } catch (Throwable ignored) { }
                    multiRawReader = null;
                }
                lensDiag("multiRaw unavailable: " + t.getMessage());
            }
        }
        captureReader = null;
        if (multiRawReader == null) {
            captureReader = ImageReader.newInstance(
                    captureSize.getWidth(), captureSize.getHeight(), format, 2);
            captureReader.setOnImageAvailableListener(
                    readerListener, cameraHandler);
        }
        // A second still reader (JPEG) for shots that are JPEG on a
        // RAW-capable lens: a zoomed RAW still is rejected by the HAL
        // (build #51), and only a JPEG still can switch lenses for the
        // zoomed field of view. When the lens has no RAW support,
        // captureReader is already JPEG and no second reader is needed.
        jpegReader = null;
        if (captureRaw) {
            final Size jpegSize =
                    largestSize(map.getOutputSizes(ImageFormat.JPEG));
            if (jpegSize != null) {
                jpegReader = ImageReader.newInstance(
                        jpegSize.getWidth(), jpegSize.getHeight(),
                        ImageFormat.JPEG, 2);
                jpegReader.setOnImageAvailableListener(
                        readerListener, cameraHandler);
            }
        }
        return true;
    }

    /** Rebuild the session for a new physical lens (or back to the
     *  logical camera when {@code physicalId} is null). The camera
     *  stays open; only the session, the readers and the per-lens caps
     *  move. Runs on the main thread (createSession touches the
     *  preview view). A no-op until the camera is open -- the lens is
     *  then applied by startCamera from the stored zoom. The user sees
     *  a ~200-500 ms black flash while the session rebuilds; no
     *  parallel preview is kept to hide it (see the docs). A fallback
     *  retry in flight for the old lens is dropped first: its
     *  preview-size reader belongs to that session, not this one. */

    /** Phase 6 Scheme A, direct-open fallback: one attempt to open a
     *  standalone rear camera id directly as the camera -- the only
     *  way to reach a lens that is not a physical camera of the
     *  logical camera. Xiaomi's vendor.camera.aux.packagelist
     *  whitelist usually blocks this: a failure is logged, remembered
     *  for this visit (never retried), and the caller falls back to
     *  the logical camera with HAL zoom. Returns true when an open
     *  was started (its result arrives in the callback from
     *  newDirectDeviceCallback); false when no attempt was made.
     *  Runs on the main thread. */
    private boolean tryDirectOpenLens(String cameraId) {
        if (cameraId == null || directOpenFailed.contains(cameraId)) {
            lensDiag("direct open " + cameraId
                    + " skipped (already failed this visit)");
            return false;
        }
        if (cameraDevice != null || cameraOpening || directOpenInFlight) {
            return false;
        }
        directOpenInFlight = true;
        directOpenTarget = cameraId;
        try {
            final CameraManager manager = (CameraManager)
                    getSystemService(Context.CAMERA_SERVICE);
            startCameraThread();
            cameraOpening = true;
            manager.openCamera(cameraId, newDirectDeviceCallback(cameraId),
                    cameraHandler);
            return true;
        } catch (Throwable t) {
            directOpenInFlight = false;
            directOpenTarget = null;
            cameraOpening = false;
            directOpenFailed.add(cameraId);
            lensDiag("direct open " + cameraId + " FAILED at open: "
                    + t.getMessage());
            return false;
        }
    }

    /** Phase 6 Scheme A, direct-open callback. One callback per open
     *  attempt, capturing its own target id: a stale callback (its
     *  open landing after closeCamera cleared the target and a newer
     *  open started, e.g. an open completing across an onPause /
     *  onResume cycle) must close its camera and walk away WITHOUT
     *  touching directOpenTarget / directOpenInFlight / cameraOpening
     *  or calling startCamera -- those belong to the newer open.
     *  A shared field callback could not tell its own open from a
     *  newer one. */
    private CameraDevice.StateCallback newDirectDeviceCallback(
            final String targetId) {
        return new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    // The open landed on the camera handler thread;
                    // the re-init touches the preview view, so it runs
                    // on the main thread. A paused or dead page (or a
                    // superseded target) just closes the camera and
                    // walks away -- the page reopens it on resume.
                    runOnUiThread(() -> {
                        if (!targetId.equals(directOpenTarget)) {
                            // Stale: a newer open owns the target
                            // fields now. Close this camera and touch
                            // nothing else.
                            try {
                                camera.close();
                            } catch (Throwable ignored) {
                            }
                            return;
                        }
                        directOpenInFlight = false;
                        if (!resumed || isFinishing() || isDestroyed()
                                || directOpenTarget == null) {
                            cameraOpening = false;
                            try {
                                camera.close();
                            } catch (Throwable ignored) {
                            }
                            directOpenTarget = null;
                            return;
                        }
                        final String target = directOpenTarget;
                        directOpenTarget = null;
                        cameraOpening = false;
                        cameraDevice = camera;
                        directCameraId = target;
                        // The directly opened camera IS the lens: its
                        // caps and readers replace the logical
                        // camera's, and the session is the legacy list
                        // session (a physical camera is not a logical
                        // camera -- there is nothing to route). The
                        // logical camera's characteristics stay in the
                        // `characteristics` field; the lens's own are
                        // read here and carried by activeLensChars.
                        CameraCharacteristics directChars = null;
                        try {
                            final CameraManager manager =
                                    (CameraManager) getSystemService(
                                            Context.CAMERA_SERVICE);
                            if (manager != null) {
                                directChars = manager.getCameraCharacteristics(
                                        target);
                                readCaps(manager, target);
                            }
                        } catch (Throwable ignored) {
                        }
                        if (directChars == null) {
                            try {
                                camera.close();
                            } catch (Throwable ignored) {
                            }
                            cameraDevice = null;
                            directCameraId = null;
                            directOpenFailed.add(target);
                            lensDiag("direct open " + target
                                    + " FAILED (characteristics unreadable)");
                            if (!isFinishing() && !isDestroyed() && resumed) {
                                startCamera();
                            }
                            return;
                        }
                        applyLensCaps(directChars);
                        buildStillReaders(directChars);
                        lensDiag("direct open " + target + " OK");
                        createSession();
                    });
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    directOpenFailed(camera);
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    directOpenFailed(camera);
                }

                private void directOpenFailed(CameraDevice camera) {
                    runOnUiThread(() -> {
                        if (!targetId.equals(directOpenTarget)) {
                            // Stale: belongs to an open that a newer
                            // one superseded. Close its camera only.
                            try {
                                camera.close();
                            } catch (Throwable ignored) {
                            }
                            return;
                        }
                        directOpenInFlight = false;
                        final String target = directOpenTarget;
                        directOpenTarget = null;
                        cameraOpening = false;
                        try {
                            camera.close();
                        } catch (Throwable ignored) {
                        }
                        if (target != null) {
                            directOpenFailed.add(target);
                            lensDiag("direct open " + target
                                    + " FAILED (callback), falling back to logical");
                        }
                        if (!isFinishing() && !isDestroyed() && resumed) {
                            startCamera();
                        }
                    });
                }
            };
    }

    /** Flip between the rear main camera and the front camera.
     *  Session-only: nothing is persisted, a cold start opens the
     *  rear, and the rear zoom ratio / flash choice / focus mode in
     *  CameraSettings are never written from the front side, so
     *  flipping back restores them exactly. The device closes and
     *  reopens cleanly through the same closeCamera/startCamera
     *  path onPause/onResume use (generations retire every stale
     *  callback); the same CAMERA permission covers both facings.
     *  Guards: no front camera, a shot in flight (capture or the
     *  non-realistic render -- developing a roll happens on the
     *  darkroom page, never under this button), a flip or open
     *  already in flight, and a front camera that already failed
     *  this visit all refuse with a toast instead of stacking
     *  opens. Runs on the UI thread. */
    private void toggleFacing() {
        if (frontId == null || frontId.equals(mainId)) {
            Toast.makeText(getApplicationContext(),
                    "这台设备没有前置摄像头。", Toast.LENGTH_SHORT).show();
            syncAllControls();
            return;
        }
        if (rendering) {
            Toast.makeText(getApplicationContext(),
                    "拍摄中，稍后再切换前后置", Toast.LENGTH_SHORT).show();
            return;
        }
        if (flipInFlight || cameraOpening) {
            Toast.makeText(getApplicationContext(),
                    "相机正在切换，稍等一下", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!frontFacing && frontOpenFailed) {
            Toast.makeText(getApplicationContext(),
                    "前置摄像头这次打不开，先用后置吧。",
                    Toast.LENGTH_SHORT).show();
            syncAllControls();
            return;
        }
        buzz(15);
        frontFacing = !frontFacing;
        // Front shoots at its native ratio; the rear ratio comes
        // back from the stored value (clampZoom is rear-aware again
        // once frontFacing is false). The stored ratio itself is
        // only ever written on the rear side.
        zoomFactor = frontFacing ? 1f
                : clampZoom(CameraSettings.getZoomRatio(this));
        pendingZoomRatio = Float.NaN;
        hideScreenFill();
        if (!permissionGranted) {
            // No camera to reopen yet: the facing is remembered for
            // this session and the permission grant opens it.
            syncAllControls();
            return;
        }
        flipInFlight = true;
        final int generation = ++flipGeneration;
        closeCamera();
        syncAllControls();
        // Safety net: if neither onConfigured nor a failure ever
        // lands (a HAL that swallows the open), the flip lock must
        // not brick the button for the rest of the visit.
        mainHandler.postDelayed(() -> {
            if (flipGeneration == generation && flipInFlight) {
                flipInFlight = false;
                if (!isFinishing() && !isDestroyed()) {
                    syncAllControls();
                }
            }
        }, 4000);
        if (resumed) {
            startCameraWhenReady();
        } else {
            flipInFlight = false;
        }
        syncAllControls();
    }

    /** The front camera could not open or configure: fall back to
     *  the rear camera instead of finishing the page, and remember
     *  the failure for this visit so the flip button refuses rather
     *  than looping. UI thread only; a shot in flight keeps the old
     *  behaviour (the caller checks rendering). */
    private void fallbackToRear(String message) {
        frontOpenFailed = true;
        frontFacing = false;
        zoomFactor = clampZoom(CameraSettings.getZoomRatio(this));
        pendingZoomRatio = Float.NaN;
        hideScreenFill();
        Toast.makeText(getApplicationContext(), message,
                Toast.LENGTH_LONG).show();
        flipInFlight = true;
        final int generation = ++flipGeneration;
        closeCamera();
        mainHandler.postDelayed(() -> {
            if (flipGeneration == generation && flipInFlight) {
                flipInFlight = false;
                if (!isFinishing() && !isDestroyed()) {
                    syncAllControls();
                }
            }
        }, 4000);
        if (resumed && permissionGranted && !isFinishing()
                && !isDestroyed()) {
            startCameraWhenReady();
        } else {
            flipInFlight = false;
        }
        syncAllControls();
    }

    /** True when this front still takes the screen fill light: no
     *  front flash unit, and the front flash choice is ON, or AUTO
     *  in a dark scene (the HAL last metered past the dark-ISO
     *  trigger, or has not metered yet -- a first shot in the dark
     *  gets the fill rather than a black frame). */
    private boolean needsScreenFill() {
        if (!frontFacing || hasFlash) return false;
        if (frontFlashMode == CameraSettings.FLASH_ON) return true;
        return frontFlashMode == CameraSettings.FLASH_AUTO
                && (lastMeteredIso < 0
                || lastMeteredIso > DARK_ISO_TRIGGER);
    }

    /** Raise the screen fill light: full-screen white at full window
     *  brightness. UI thread only. */
    private void showScreenFill() {
        screenFillActive = true;
        try {
            final android.view.WindowManager.LayoutParams attrs =
                    getWindow().getAttributes();
            savedScreenBrightness = attrs.screenBrightness;
            attrs.screenBrightness = 1f;
            getWindow().setAttributes(attrs);
        } catch (Throwable ignored) {
        }
        if (screenFillView != null) screenFillView.setAlpha(1f);
    }

    /** Drop the screen fill light and restore the window
     *  brightness. Safe from any thread (posts to the UI thread)
     *  and idempotent, so every capture exit can call it. */
    private void hideScreenFill() {
        if (!screenFillActive) return;
        screenFillActive = false;
        runOnUiThread(() -> {
            if (screenFillView != null) screenFillView.setAlpha(0f);
            try {
                final android.view.WindowManager.LayoutParams attrs =
                        getWindow().getAttributes();
                attrs.screenBrightness = savedScreenBrightness;
                getWindow().setAttributes(attrs);
            } catch (Throwable ignored) {
            }
        });
    }

    private void startCamera() {
        if (cameraDevice != null || cameraOpening || !permissionGranted) return;
        syncAllControls();
        startCameraThread();
        try {
            final CameraManager manager =
                    (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            // One logical rear camera (the CDD primary, lowest
            // numeric rear id) or, after a flip, the front camera
            // (lowest numeric front id) -- both resolved in
            // resolveZoomLenses. Rear zoom is a HAL ratio on the
            // logical camera, never a physical-lens switch; the
            // front camera is a plain single lens.
            if (frontFacing && frontId == null) {
                // The front camera vanished from the enumeration
                // (HAL crash recovery): open the rear instead of
                // stranding the page on a facing with no camera.
                frontFacing = false;
            }
            final String cameraId = frontFacing ? frontId : mainId;
            if (cameraId == null) {
                // fix108: a delayed enumeration retry is still
                // outstanding (the camera service may just be
                // recovering from a HAL crash) -- don't conclude
                // "no camera" yet; the retry opens the camera when
                // it lands. Returning silently leaves the page
                // usable in the meantime.
                if (zoomResolveRetryPending) return;
                showErrorAndFinish("这台设备没有摄像头。");
                return;
            }
            if (frontFacing) {
                // Native ratio only; the stored rear ratio is not
                // read, clamped or written from the front side.
                zoomFactor = 1f;
            } else {
                zoomFactor = clampZoom(CameraSettings.getZoomRatio(this));
                // Phase 6: write the clamped value back. The stored ratio
                // used to keep a value the HAL never applied (a 5x the
                // range clipped to 4x, a 0.6x with no range), so the next
                // launch, the editor and the shot disagreed about the lens.
                CameraSettings.setZoomRatio(this, zoomFactor);
            }
            // Four-segment design: the camera always opens as the
            // plain logical camera -- no physical routing, no direct
            // open. The focal segments are only zoom ratios; the HAL
            // switches lenses itself.
            characteristics = manager.getCameraCharacteristics(cameraId);
            // The caps follow the camera being opened.
            readCaps(manager, cameraId);
            final Integer sensor =
                    characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensorOrientation = sensor == null ? 0 : sensor;
            applyLensCaps(characteristics);
            if (!buildStillReaders(characteristics)) {
                if (frontFacing) {
                    // No usable front output (no stream map / still
                    // size): back to the rear camera, not off the
                    // page. captureRaw follows buildStillReaders, so
                    // a front camera without RAW simply built a JPEG
                    // reader above -- the latent is JPEG and the
                    // render path is unchanged.
                    fallbackToRear("前置摄像头没有可用的输出，已切回后置。");
                } else {
                    flipInFlight = false;
                    showErrorAndFinish("这台设备没有可用的相机输出。");
                }
                return;
            }
            // Caps now describe the camera being opened: re-sync so
            // flash/MF/EV/segment state is right before the first
            // preview frame, not only after onConfigured.
            syncAllControls();
            cameraOpening = true;
            manager.openCamera(cameraId,
                    newDeviceCallback(++deviceGeneration, frontFacing),
                    cameraHandler);
        } catch (CameraAccessException e) {
            cameraOpening = false;
            if (frontFacing && !rendering) {
                fallbackToRear("前置摄像头打不开，已切回后置。");
            } else {
                flipInFlight = false;
                showErrorAndFinish("相机打不开：" + e.getMessage());
            }
        } catch (Throwable t) {
            cameraOpening = false;
            if (frontFacing && !rendering) {
                fallbackToRear("前置摄像头出错，已切回后置。");
            } else {
                flipInFlight = false;
                showErrorAndFinish("相机出错：" + t.getMessage());
            }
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
    /** Preview size: the smallest the GPU has to push. The old rule took
     *  the largest buffer with long edge <= 1920 (1920x1440 on this
     *  phone), which made the viewfinder lag; a preview only needs to
     *  cover the ~800px-wide viewfinder. Cap the long edge at 1280 and
     *  prefer the 4:3 sizes (the capture aspect), so the rotated preview
     *  fills the 3:4 viewfinder with no crop. */
    private static Size pickPreviewSize(Size[] sizes) {
        if (sizes == null || sizes.length == 0) return null;
        Size best = null;
        for (Size s : sizes) {
            final int edge = Math.max(s.getWidth(), s.getHeight());
            if (edge > 1280 || !isFourThree(s)) continue;
            if (best == null || area(s) > area(best)) best = s;
        }
        if (best != null) return best;
        for (Size s : sizes) {
            final int edge = Math.max(s.getWidth(), s.getHeight());
            if (edge > 1280) continue;
            if (best == null || area(s) > area(best)) best = s;
        }
        if (best != null) return best;
        best = sizes[0];
        for (Size s : sizes) {
            if (area(s) < area(best)) best = s;
        }
        return best;
    }

    private static long area(Size s) {
        return (long) s.getWidth() * s.getHeight();
    }

    /** 4:3 within 2% (either orientation). */
    private static boolean isFourThree(Size s) {
        final float r = (float) s.getWidth() / s.getHeight();
        return Math.abs(r - 4f / 3f) < 0.02f || Math.abs(r - 3f / 4f) < 0.02f;
    }

    /** Rotation (degrees, clockwise) the preview buffer needs to appear
     *  upright on this display: sensor orientation minus display
     *  rotation. Back camera, portrait, sensor 90 -> 90. */
    private int previewRotationDeg() {
        final int displayDeg;
        switch (getWindowManager().getDefaultDisplay().getRotation()) {
            case Surface.ROTATION_90: displayDeg = 90; break;
            case Surface.ROTATION_180: displayDeg = 180; break;
            case Surface.ROTATION_270: displayDeg = 270; break;
            default: displayDeg = 0; break;
        }
        return (sensorOrientation - displayDeg + 360) % 360;
    }

    /** The preview's displayed width: swapped when the buffer is rotated
     *  90/270 (a landscape buffer shows as a portrait picture). */
    private int displayedPreviewWidth() {
        if (previewSize == null) return 3;
        final int rot = previewRotationDeg();
        return (rot == 90 || rot == 270) ? previewSize.getHeight()
                : previewSize.getWidth();
    }

    /** The preview's displayed height (see displayedPreviewWidth). */
    private int displayedPreviewHeight() {
        if (previewSize == null) return 4;
        final int rot = previewRotationDeg();
        return (rot == 90 || rot == 270) ? previewSize.getWidth()
                : previewSize.getHeight();
    }

    /** Rotate + scale-to-fill the preview so it appears upright and
     *  fills the viewfinder with no stretch. The matrix follows the
     *  Camera2Basic sample exactly, keyed on the DISPLAY rotation:
     *  the framework already accounts for the sensor orientation in
     *  the buffer, so this transform only corrects for the display.
     *  The old code rotated by the sensor-relative angle in portrait
     *  and showed the scene sideways (build #51). No-op until the
     *  view is measured and the preview size is known. */
    private void configurePreviewTransform() {
        if (previewView == null || previewSize == null) return;
        final int vw = previewView.getWidth();
        final int vh = previewView.getHeight();
        if (vw <= 0 || vh <= 0) {
            previewView.post(this::configurePreviewTransform);
            return;
        }
        final int rotation =
                getWindowManager().getDefaultDisplay().getRotation();
        final Matrix matrix = new Matrix();
        final RectF viewRect = new RectF(0, 0, vw, vh);
        final RectF bufferRect = new RectF(0, 0, previewSize.getHeight(),
                previewSize.getWidth());
        final float cx = viewRect.centerX();
        final float cy = viewRect.centerY();
        if (rotation == Surface.ROTATION_90
                || rotation == Surface.ROTATION_270) {
            bufferRect.offset(cx - bufferRect.centerX(),
                    cy - bufferRect.centerY());
            matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL);
            final float scale = Math.max(vh / (float) previewSize.getHeight(),
                    vw / (float) previewSize.getWidth());
            matrix.postScale(scale, scale, cx, cy);
            matrix.postRotate(90 * (rotation - 2), cx, cy);
        } else if (rotation == Surface.ROTATION_180) {
            matrix.postRotate(180, cx, cy);
        }
        if (frontFacing) {
            // Selfie preview mirrors like a mirror (the captured
            // still is NOT mirrored -- JPEG_ORIENTATION only rotates,
            // see jpegOrientation). postScale applies in view space,
            // after the display-rotation correction above, so the
            // displayed picture flips horizontally at any rotation.
            // Rebuilt on every createSession, so a flip re-mirrors
            // or un-mirrors with the new session; a skin toggle does
            // not touch the transform and cannot lose it.
            matrix.postScale(-1f, 1f, cx, cy);
        }
        previewView.setTransform(matrix);
    }

    /** Phase 6 (v1 audit S-03): the device callback, one per open,
     *  capturing its own generation. A shared field callback could
     *  not tell its own open from a newer one: an onOpened landing
     *  after closeCamera (and a newer startCamera) used to adopt the
     *  stale device and build a session for it, and a late
     *  onDisconnected / onError from a dropped device used to close
     *  the current camera and finish the page -- the #111/#112 exit
     *  class, where a device error from the old open killed the new
     *  visit. A stale callback closes its own camera and walks away
     *  WITHOUT touching cameraOpening / cameraDevice or finishing
     *  the page -- those belong to the newer open. (Same pattern as
     *  newDirectDeviceCallback and newSessionStateCallback.)
     *
     *  <p>The generation alone identifies the open; onDisconnected /
     *  onError also check the device object, so a callback from a
     *  device this page never owned (or no longer owns) is dropped
     *  even if the generation somehow matches. */
    private CameraDevice.StateCallback newDeviceCallback(
            final int generation, final boolean facingFront) {
        return new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    // Stale open (closeCamera ran, or a newer open
                    // started, while the HAL was still opening this
                    // one): close it and walk away. cameraOpening
                    // belongs to the newer open; cameraDevice is
                    // either null or the newer device -- never this
                    // one. A second guard: a device is already owned.
                    if (generation != deviceGeneration
                            || cameraDevice != null) {
                        try { camera.close(); } catch (Throwable ignored) { }
                        return;
                    }
                    // Phase 6: the open callback can land after the
                    // activity is already finishing (a fast back-press
                    // while the HAL was still opening). Building a
                    // session for a dead page used to crash on the
                    // editor-return path -- close the camera and walk
                    // away instead.
                    if (isFinishing() || isDestroyed()) {
                        cameraOpening = false;
                        try { camera.close(); } catch (Throwable ignored) { }
                        return;
                    }
                    cameraOpening = false;
                    cameraDevice = camera;
                    createSession();
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    // Stale device: not this open, or not the device
                    // this page owns any more -- drop it. Closing the
                    // current camera and finishing the page for
                    // another device's disconnect would be the #111
                    // exit all over again.
                    if (generation != deviceGeneration
                            || camera != cameraDevice) return;
                    cameraOpening = false;
                    if (facingFront && frontFacing && !rendering) {
                        // Front device died outside a shot: fall back
                        // to the rear camera instead of leaving the
                        // page. (Mid-shot keeps the old finish: the
                        // still in flight owns the session.)
                        runOnUiThread(() -> fallbackToRear(
                                "前置摄像头已断开，已切回后置。"));
                        return;
                    }
                    flipInFlight = false;
                    closeCamera();
                    showErrorAndFinish("相机已断开。");
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    // Same guard as onDisconnected: only the current
                    // device's error may close the camera and finish
                    // the page.
                    if (generation != deviceGeneration
                            || camera != cameraDevice) return;
                    cameraOpening = false;
                    if (facingFront && frontFacing && !rendering) {
                        runOnUiThread(() -> fallbackToRear(
                                "前置摄像头出错（" + error
                                        + "），已切回后置。"));
                        return;
                    }
                    flipInFlight = false;
                    closeCamera();
                    showErrorAndFinish("相机出错（" + error + "）。");
                }
            };
    }

    private void createSession() {
        try {
            final SurfaceTexture texture = previewView.getSurfaceTexture();
            if (texture == null || cameraDevice == null) {
                // fix111: no session was built, so release the
                // configuring lock -- otherwise a later segment tap
                // would queue forever against a session that never
                // settles (same reason the catch below clears it).
                // A rebuild's phase 2 reaches here after the old
                // session closed; the preview surface can be gone
                // if the view tore down in that window.
                sessionConfiguring = false;
                return;
            }
            // S-11: a previous session is still live (the startPreview
            // retry reaches here with the session whose preview failed
            // to start). Close it before building the replacement --
            // the old code left it running with a Surface nobody
            // released. Rebuilds and restores already nulled the
            // field, so this is a no-op for those.
            if (captureSession != null) {
                try { captureSession.close(); } catch (Throwable ignored) { }
                captureSession = null;
            }
            // fix108: this build's generation, and its own Surface.
            // onConfigured lands ~500 ms later; a second createSession
            // in that window must not let the first session's callback
            // read the new build's Surface (see sessionGeneration).
            final int generation = ++sessionGeneration;
            sessionConfiguring = true;
            if (previewSize != null) {
                texture.setDefaultBufferSize(
                        previewSize.getWidth(), previewSize.getHeight());
                // Material You: the view is sized to the DISPLAYED
                // aspect (swapped when the buffer is rotated 90/270, so
                // a landscape buffer shows as a portrait 3:4 picture),
                // and the transform rotates it upright with no stretch.
                previewView.setAspectRatio(displayedPreviewWidth(),
                        displayedPreviewHeight());
                configurePreviewTransform();
                // Polish: the housing follows the real preview aspect,
                // so the frame hugs the preview with no empty bands.
                finderHousing.post(() -> layoutHousing());
            }
            previewSurface = new Surface(texture);
            // fix108: the Surface this session was built with, frozen
            // here -- the callback must use this one, never the live
            // previewSurface field (a newer build may have replaced
            // it by the time onConfigured lands).
            final Surface sessionSurface = previewSurface;
            final List<Surface> targets = new ArrayList<>();
            targets.add(previewSurface);
            // Phase 6: closeCamera (onPause, or a disconnect) nulls the
            // readers; a session built from a null reader's surface used
            // to throw here instead of degrading to preview-only.
            if (multiRawReader != null) targets.add(multiRawReader.getSurface());
            if (captureReader != null) targets.add(captureReader.getSurface());
            if (jpegReader != null) targets.add(jpegReader.getSurface());
            cameraDevice.createCaptureSession(targets,
                    newSessionStateCallback(generation, sessionSurface),
                    cameraHandler);
        } catch (CameraAccessException e) {
            // fix108: no session was built, so release the
            // configuring lock -- otherwise a later segment tap would
            // queue forever against a session that never settles.
            sessionConfiguring = false;
            if (frontFacing && !rendering) {
                runOnUiThread(() -> fallbackToRear(
                        "前置摄像头打不开，已切回后置。"));
            } else {
                flipInFlight = false;
                showErrorAndFinish("相机打不开：" + e.getMessage());
            }
        } catch (RuntimeException e) {
            // Phase 6 (v1 audit S-12): createCaptureSession can also
            // throw unchecked -- an IllegalArgumentException for a
            // Surface the session never saw, an IllegalStateException
            // for a device that closed under us. Without this the
            // exception escapes uncaught (the #108 class: an
            // unconfigured Surface killing the process) and the
            // configuring lock stays held, so later segment taps
            // queue forever. Same handling as the CameraAccessException
            // branch, as a separate catch -- not a combined
            // multi-catch: the #109 lesson is that a subclass cannot
            // share a multi-catch with its superclass, and a combined
            // catch here would invite exactly that mistake in a
            // later edit.
            sessionConfiguring = false;
            if (frontFacing && !rendering) {
                runOnUiThread(() -> fallbackToRear(
                        "前置摄像头打不开，已切回后置。"));
            } else {
                flipInFlight = false;
                showErrorAndFinish("相机打不开：" + e.getMessage());
            }
        }
    }

    /** The session callback. fix108: the callback is bound to the
     *  generation and the Surface its createSession built -- a
     *  callback from an older build (a second createSession ran while
     *  this one was still configuring) is ignored outright, and the
     *  preview request is built with the frozen Surface, never the
     *  live previewSurface field. On a configured session the preview
     *  starts and the controls re-sync on the main thread (the lens
     *  may have changed the flash/MF availability -- the initial open
     *  applies the stored lens's caps, and no sync follows it
     *  otherwise). */
    private CameraCaptureSession.StateCallback newSessionStateCallback(
            final int generation, final Surface sessionSurface) {
        return new CameraCaptureSession.StateCallback() {
            @Override
            public void onConfigured(CameraCaptureSession session) {
                // fix108: stale build (a newer createSession already
                // ran), or the camera / page is gone -- this session
                // is not ours any more; the newer build's own
                // callback starts the preview.
                if (generation != sessionGeneration) {
                    // S-10: the HAL configured a session nobody owns.
                    // Close it, or it stays live with a Surface
                    // nobody releases.
                    session.close();
                    return;
                }
                if (cameraDevice == null || isFinishing() || isDestroyed()) {
                    sessionConfiguring = false;
                    session.close();
                    return;
                }
                captureSession = session;
                if (!startPreview(sessionSurface)) {
                    // The preview could not start (see startPreview:
                    // it already retried once or toasted). Release
                    // the configuring lock so the page stays usable --
                    // a segment tap rebuilds the session.
                    sessionConfiguring = false;
                    return;
                }
                sessionConfiguring = false;
                previewStartRetryUsed = false;
                // The post can run after the page died (a session
                // configuring across onDestroy): a destroyed page has
                // no controls to sync, and syncAllControls would
                // re-register the level sensor on a dead page.
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    // The flip (if any) has landed: the new facing's
                    // preview is running, so the next flip may go.
                    flipInFlight = false;
                    // fix108: a segment tap queued while this session
                    // was configuring -- apply the latest target
                    // BEFORE syncing the controls, so the segment UI
                    // never flickers back to the old lens first.
                    final float pending = pendingZoomRatio;
                    pendingZoomRatio = Float.NaN;
                    if (!Float.isNaN(pending)
                            && Math.abs(pending - zoomFactor) > 0.01f) {
                        setZoomRatio(pending);
                    }
                    syncAllControls();
                });
            }

            @Override
            public void onClosed(CameraCaptureSession session) {
                // No-op: the lens-rebuild machinery that used to run
                // its second half here was deleted (S-29 -- segment
                // switching is ratio-only, no session is ever rebuilt
                // for a lens). Sessions are closed, not rebuilt.
            }

            @Override
            public void onConfigureFailed(CameraCaptureSession session) {
                // fix108: a stale build's failure must not trigger
                // the fallback -- the newer build owns the session now.
                if (generation != sessionGeneration) return;
                if (cameraDevice == null || isFinishing() || isDestroyed()) {
                    sessionConfiguring = false;
                    return;
                }
                sessionConfiguring = false;
                if (multiRawReader != null && !multiRawDisabled
                        && !rendering) {
                    // The multi-resolution RAW stream broke session
                    // configuration on this HAL: rebuild with the
                    // legacy readers once and carry on -- preview
                    // and JPEG/1x RAW must not regress for a
                    // capability the device only half-advertised.
                    multiRawDisabled = true;
                    lensDiag("multiRaw session configure failed, "
                            + "falling back to legacy readers");
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (buildStillReaders(characteristics)) {
                            createSession();
                        } else {
                            showErrorAndFinish("相机预览配置失败。");
                        }
                    });
                } else if (frontFacing && !rendering) {
                    runOnUiThread(() -> fallbackToRear(
                            "前置摄像头预览配置失败，已切回后置。"));
                } else {
                    flipInFlight = false;
                    showErrorAndFinish("相机预览配置失败。");
                }
            }
        };
    }

    /** Start the repeating preview request on one session's own
     *  Surface. Returns false when the request could not be issued.
     *  fix108: the #108 crash was an IllegalArgumentException here
     *  (a Surface the session never saw, after a second createSession
     *  swapped the field) that only CameraAccessException was caught
     *  for -- the exception escaped and killed the process. Now an
     *  IllegalArgumentException / RuntimeException rebuilds the
     *  session once, and only a second failure toasts and stays on
     *  the camera page -- a failed preview must never kill the app. */
    private boolean startPreview(Surface previewSurface) {
        try {
            captureSession.setRepeatingRequest(
                    buildPreviewRequest(previewSurface), previewCaptureCallback,
                    cameraHandler);
            return true;
        } catch (CameraAccessException e) {
            showErrorAndFinish("相机预览启动失败：" + e.getMessage());
            return false;
        } catch (RuntimeException e) {
            android.util.Log.w("CameraActivity",
                    "startPreview failed: " + e);
            if (rendering) {
                // A shot is in flight (the fallback still's own
                // onConfigured can land here): never rebuild the
                // session under the still -- the shot flow's restore
                // rebuilds it after the still lands.
                return false;
            }
            if (!previewStartRetryUsed) {
                previewStartRetryUsed = true;
                mainHandler.post(() -> {
                    if (cameraDevice == null || isFinishing()
                            || isDestroyed()) return;
                    if (rendering) {
                        // A shot started between the failure and this
                        // post: rebuilding the session under the still
                        // would leak the shot's session and let the
                        // fallback close the wrong one. Try once more
                        // after the shot should have settled; if a
                        // long (DNG) shot is still running then, give
                        // up -- the page stays alive and the next
                        // segment tap rebuilds the session.
                        mainHandler.postDelayed(() -> {
                            if (cameraDevice == null || isFinishing()
                                    || isDestroyed() || rendering) return;
                            createSession();
                        }, 1000);
                        return;
                    }
                    createSession();
                });
            } else {
                runOnUiThread(() -> Toast.makeText(getApplicationContext(),
                        "相机预览启动失败。", Toast.LENGTH_SHORT).show());
            }
            return false;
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
        applyCaptureSettings(builder, false);
        final CaptureRequest request = builder.build();
        // Remember whether this preview runs the capped exposure: the
        // callback uses it to know the HAL has stopped metering and a
        // re-meter burst is needed (see previewCaptureCallback). The
        // capped path is the only AE-off path in auto mode -- manual
        // mode sets its own exposure and never re-meters.
        final Integer aeMode = request.get(CaptureRequest.CONTROL_AE_MODE);
        cappedPreviewActive = aeMode != null
                && aeMode.intValue() == CameraMetadata.CONTROL_AE_MODE_OFF
                && !(manualSensor && CameraSettings.isManual(this));
        return request;
    }

    private int continuousPictureAfMode() {
        final CameraCharacteristics c = lensCharacteristics();
        if (c == null) return -1;
        final int[] modes =
                c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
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
        // The fill light belongs to the open camera's still; never
        // leave the window at full brightness behind a closed one.
        hideScreenFill();
        // fix108: retire every in-flight session build -- a
        // configure callback landing after this close is stale and
        // must not touch captureSession or start a preview.
        sessionGeneration++;
        // Phase 6 (v1 audit S-03): retire every in-flight device
        // open too -- a device callback landing after this close is
        // stale and must not adopt its device or finish the page.
        deviceGeneration++;
        sessionConfiguring = false;
        previewStartRetryUsed = false;
        // Phase 6 Scheme A: the direct-open state belongs to the open
        // camera; a direct open in flight must not survive into the
        // next open. The next startCamera resolves the lens from the
        // stored zoom again.
        directCameraId = null;
        directOpenInFlight = false;
        directOpenTarget = null;
        // A tap-focus lock belongs to this session; the box goes away
        // with it. hideFocusBox is thread-safe (postInvalidate), so
        // this is fine from the camera thread's disconnect/error path.
        tapFocusRegions = null;
        focusTapRegions = null;
        focusTapInFlight = false;
        if (overlayView != null) overlayView.hideFocusBox();
        // The capped exposure and its metering belong to this session
        // too: a stale re-meter burst must not fire into the next
        // open (sessionGeneration already guards it, but the flags
        // must not carry over), and the next open re-meters from
        // scratch instead of trusting the old scene's values.
        cappedPreviewActive = false;
        remeterInFlight = false;
        lastRemeterAtMs = 0L;
        lastMeteredIso = -1;
        lastMeteredExposureNs = -1L;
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
        if (multiRawReader != null) {
            try {
                multiRawReader.close();
            } catch (Throwable ignored) {
            }
            multiRawReader = null;
        }
        if (captureReader != null) {
            try {
                captureReader.close();
            } catch (Throwable ignored) {
            }
            captureReader = null;
        }
        if (jpegReader != null) {
            try {
                jpegReader.close();
            } catch (Throwable ignored) {
            }
            jpegReader = null;
        }
        rawFailedRatios.clear();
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
                || session == null
                || (captureReader == null && multiRawReader == null)) return;
        rendering = true;
        if (shutterView != null) shutterView.setEnabled(false);
        setStatus("拍摄中…");
        // This shot's format: DNG only on a lens's native ratio with
        // RAW support. A zoomed still is a JPEG (see stillReader) --
        // a zoomed RAW still is rejected by the HAL, and only a JPEG
        // still can switch to the ultra-wide/tele lens for the zoomed
        // field of view. Phase 6 Scheme A: the old "1x" test is the
        // special case of this on the logical camera -- on a directly
        // opened lens the question is whether THAT lens supports RAW (see
        // captureRaw, set per lens in buildStillReaders) and whether
        // the shot is on its native ratio (see effectiveZoomRatio).
        // Phase 6: a fallback session only carries a JPEG reader, so a
        // shot on it is JPEG whatever the zoom says.
        // RAW at every segment the HAL can do it: the zoom ratio
        // rides the RAW request like a JPEG one. A segment whose
        // RAW already failed this visit shoots JPEG directly.
        stillZoomRatio = effectiveZoomRatio();
        captureStillRaw = captureRaw
                && fallbackStillReader == null
                && !rawFailedRatios.contains(ratioKey(stillZoomRatio));
        stillRetried = false;
        rawFellBack = false;
        stillLanded = false;
        stillRawPhysicalId = null;
        shotGeneration++;
        fallbackStillNoZoom = false;
        buzz(25);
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
                        + (captureStillRaw ? ".dng" : ".jpg"));
            } else {
                captureTarget = new File(getCacheDir(),
                        "phase1-capture-" + System.currentTimeMillis()
                        + (captureStillRaw ? ".dng" : ".jpg"));
            }
            if (needsScreenFill()) {
                // Front flash without a flash unit: raise the screen
                // fill light, re-issue the preview AE-on under it
                // (the capped exposure stands down while the fill is
                // up), give the HAL ~400 ms to meter the lit scene,
                // then take the still on the same session. The fill
                // drops in onCaptured / reportCaptureFailure, and a
                // fallback-still rebuild keeps it up for the retry.
                // A flip cannot intervene: rendering blocks it.
                showScreenFill();
                refreshPreview();
                mainHandler.postDelayed(() -> {
                    if (!rendering || isFinishing() || isDestroyed()) {
                        hideScreenFill();
                        return;
                    }
                    if (cameraDevice == null
                            || captureSession != session) {
                        hideScreenFill();
                        reportCaptureFailure("拍摄失败：相机已关闭。");
                        return;
                    }
                    doStillCapture(session);
                }, 400);
            } else if (needsFlashPrecapture()) {
                // Material You: flash needs an AE precapture metering pass
                // before the still, or the flash never fires (build #36 bug:
                // the AE mode was set on the request, but no precapture ever
                // ran, so the HAL never metered for flash). Manual exposure
                // has no AE and no flash by design.
                runFlashPrecapture(session);
            } else {
                doStillCapture(session);
            }
        } catch (Throwable t) {
            reportCaptureFailure("拍摄失败：" + t.getMessage());
        }
    }

    /** True when the still needs an AE precapture pass: auto exposure
     *  with the flash on or auto, on a device that has a flash. */
    private boolean needsFlashPrecapture() {
        if (!hasFlash) return false;
        final long shutterNs = CameraSettings.getShutterNs(this);
        final int iso = CameraSettings.getIso(this);
        if (manualSensor && (shutterNs != CameraSettings.SHUTTER_AUTO
                || iso != CameraSettings.ISO_AUTO)) return false;
        final int flash = CameraSettings.getFlash(this);
        return flash == CameraSettings.FLASH_ON
                || flash == CameraSettings.FLASH_AUTO;
    }

    /** Fire the AE precapture trigger, wait for the metering to settle,
     *  then take the still. The delay is fixed (700 ms) rather than
     *  state-watched: the trigger result itself does not report the
     *  converged state, and a missed state would stall the shutter
     *  forever. If the trigger itself throws, capture immediately. */
    private void runFlashPrecapture(final CameraCaptureSession session) {
        try {
            final CaptureRequest.Builder b = cameraDevice.createCaptureRequest(
                    CameraDevice.TEMPLATE_PREVIEW);
            b.addTarget(previewSurface);
            applyCaptureSettings(b, false);
            b.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                    CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START);
            session.capture(b.build(), null, cameraHandler);
        } catch (Throwable ignored) {
            // Precapture unavailable: the still still goes ahead.
        }
        if (cameraHandler != null) {
            cameraHandler.postDelayed(() -> doStillCapture(session), 700);
        } else {
            doStillCapture(session);
        }
    }

    /** The still's ImageReader for size diagnosis; null in
     *  multi-resolution RAW mode (the size follows the active
     *  physical lens). Phase 6: a fallback session's preview-size
     *  JPEG reader while one is set. */
    private ImageReader stillReader() {
        if (fallbackStillReader != null) return fallbackStillReader;
        if (captureStillRaw) return captureReader;
        return jpegReader != null ? jpegReader : captureReader;
    }

    /** The surface this still targets. */
    private Surface stillSurface() {
        if (fallbackStillReader != null) {
            return fallbackStillReader.getSurface();
        }
        if (captureStillRaw) {
            return multiRawReader != null
                    ? multiRawReader.getSurface()
                    : captureReader.getSurface();
        }
        return jpegReader != null ? jpegReader.getSurface()
                : captureReader.getSurface();
    }

    private static String ratioKey(float ratio) {
        return String.valueOf(Math.round(ratio * 20f));
    }

    /** RAW failed on this segment (HAL refusal, exception, or
     *  watchdog): remember the ratio for this visit and re-shoot
     *  as a zoomed JPEG on the SAME session -- no session rebuild,
     *  framing and lens switching exactly like a JPEG shot.
     *  Returns false when no JPEG reader exists or this shot
     *  already fell back. */
    private boolean tryRawToJpegFallback(
            final CameraCaptureSession session) {
        if (!captureStillRaw || rawFellBack || jpegReader == null
                || session == null || stillLanded) return false;
        rawFellBack = true;
        rawFailedRatios.add(ratioKey(stillZoomRatio));
        captureStillRaw = false;
        if (pendingRawImage != null) {
            try { pendingRawImage.close(); } catch (Throwable ignored) { }
            pendingRawImage = null;
        }
        pendingResult = null;
        if (captureTarget != null
                && captureTarget.getName().toLowerCase(java.util.Locale.US)
                        .endsWith(".dng")) {
            final String name = captureTarget.getName();
            captureTarget = new File(captureTarget.getParentFile(),
                    name.substring(0, name.length() - 4) + ".jpg");
        }
        lensDiag("raw still failed at ratio=" + stillZoomRatio
                + ", falling back to zoomed JPEG this visit");
        doStillCapture(session);
        return true;
    }

    /** The still capture itself (was the body of takePicture). */
    private void doStillCapture(final CameraCaptureSession session) {
        try {
            final CaptureRequest.Builder builder = cameraDevice.createCaptureRequest(
                    CameraDevice.TEMPLATE_STILL_CAPTURE);
            builder.addTarget(stillSurface());
            // Detail pass: the still uses the same settings as the preview
            // (exposure, flash, white balance, metering, manual, zoom), so
            // what the user sees is what the still gets. A DNG still gets
            // no zoom control (see applyCaptureSettings); a zoomed still
            // is a JPEG from stillReader.
            applyCaptureSettings(builder, true);
            // Phase 6 orientation: snapshot this shot's orientation
            // once, here -- the DNG writer reads it later, when the
            // phone may already have moved, and the JPEG tag is set
            // from the same value, so the two formats agree.
            final int orientation = jpegOrientation();
            stillDngOrientation = dngOrientationFor(orientation);
            if (captureStillRaw) {
                // Photo-Pro-grade DNG metadata, generic: physical
                // results (the active lens's exposure/focal/
                // aperture) and the lens shading map, both of
                // which DngCreator embeds when present.
                try {
                    final int[] shadingModes = lensCharacteristics().get(
                            CameraCharacteristics
                                    .STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES);
                    if (shadingModes != null && containsInt(shadingModes,
                            CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON)) {
                        builder.set(CaptureRequest
                                        .STATISTICS_LENS_SHADING_MAP_MODE,
                                CameraMetadata
                                        .STATISTICS_LENS_SHADING_MAP_MODE_ON);
                    }
                } catch (Throwable ignored) {
                }
            }
            if (!captureStillRaw) {
                builder.set(CaptureRequest.JPEG_ORIENTATION, orientation);
                // Low-light: a JPEG still gets the HAL's best denoise.
                // (A DNG is unprocessed sensor data by definition -- there
                // is nothing to denoise, and the capped auto exposure in
                // applyCaptureSettings is what keeps its ISO down.)
                if (noiseReductionModes != null && containsInt(noiseReductionModes,
                        CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)) {
                    builder.set(CaptureRequest.NOISE_REDUCTION_MODE,
                            CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY);
                }
            }
            session.capture(builder.build(), stillCallback, cameraHandler);
            if (captureStillRaw) {
                // RAW watchdog: a HAL that silently never delivers
                // a zoomed RAW frame must not hang the shutter.
                // 8 s is far past any capped/manual exposure here.
                final int generation = shotGeneration;
                mainHandler.postDelayed(() -> {
                    if (generation == shotGeneration && rendering
                            && captureStillRaw && !stillLanded
                            && cameraDevice != null
                            && !isFinishing() && !isDestroyed()) {
                        if (!tryRawToJpegFallback(session)) {
                            reportCaptureFailure("拍摄失败：RAW 没有返回。");
                        }
                    }
                }, 8000);
            }
        } catch (CameraAccessException e) {
            if (!tryRawToJpegFallback(session)
                    && !tryFallbackStillCapture()) {
                reportCaptureFailure("拍摄失败：" + e.getMessage());
            }
        } catch (Throwable t) {
            if (!tryRawToJpegFallback(session)
                    && !tryFallbackStillCapture()) {
                reportCaptureFailure("拍摄失败：" + t.getMessage());
            }
        }
    }

    /**
     * Phase 6: one retry after the HAL refuses a still. The full-size
     * capture is refused -- usually a size the HAL will not take with
     * the current lens, or a zoom the HAL cannot do at that size -- so
     * the retry rebuilds the session once with a smaller JPEG reader
     * (see rebuildSessionForFallbackStill) and shoots again. Returns
     * true when a retry was started; a second refusal is reported,
     * never retried again.
     */
    private boolean tryFallbackStillCapture() {
        if (stillRetried) return false;
        stillRetried = true;
        rebuildSessionForFallbackStill();
        return true;
    }

    /**
     * Phase 6: rebuild the session for one fallback still. The camera
     * stays open; only the session is rebuilt, with a JPEG reader at
     * the fallback size instead of the full-size readers. The retry
     * shoots JPEG at 1x with no zoom control, and the capture target
     * is renamed to .jpg when it was .dng (the darkroom picks RAW vs
     * JPEG by extension).
     *
     * <p>The normal session is restored after the still lands (the
     * fallback reader's listener calls
     * restoreNormalSessionAfterFallback), and after a capture failure
     * on the fallback session (reportCaptureFailure does the same) --
     * so later shots in the same visit get their RAW and full size
     * back. takePicture forces JPEG while the fallback session is up,
     * so no DNG/JPEG mismatch can happen in that window.
     */
    private void rebuildSessionForFallbackStill() {
        if (captureSession != null) {
            try { captureSession.close(); } catch (Throwable ignored) { }
            captureSession = null;
        }
        if (fallbackStillReader != null) {
            try { fallbackStillReader.close(); } catch (Throwable ignored) { }
            fallbackStillReader = null;
        }
        final Size size = fallbackStillSize();
        if (size == null || cameraDevice == null) {
            reportCaptureFailure("拍摄失败：没有可用的成片尺寸。");
            return;
        }
        fallbackStillReader = ImageReader.newInstance(
                size.getWidth(), size.getHeight(), ImageFormat.JPEG, 2);
        fallbackStillReader.setOnImageAvailableListener(readerListener, cameraHandler);
        captureStillRaw = false;
        fallbackStillNoZoom = true;
        if (captureTarget != null
                && captureTarget.getName().toLowerCase(java.util.Locale.US)
                        .endsWith(".dng")) {
            final String name = captureTarget.getName();
            captureTarget = new File(captureTarget.getParentFile(),
                    name.substring(0, name.length() - 4) + ".jpg");
        }
        final List<Surface> targets = new ArrayList<>();
        // fix108: the Surface this session was built with -- the
        // callback uses this frozen one, never the live
        // previewSurface field (same race as the normal session).
        final Surface fallbackPreviewSurface = previewSurface;
        if (fallbackPreviewSurface != null) targets.add(fallbackPreviewSurface);
        targets.add(fallbackStillReader.getSurface());
        // Phase 6 (v1 audit S-02): the generation this build belongs
        // to, for the onConfigured guard below -- the same guard as
        // the normal session (see newSessionStateCallback).
        final int fallbackGeneration = sessionGeneration;
        try {
            cameraDevice.createCaptureSession(targets,
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession session) {
                            // Phase 6 (v1 audit S-02): a newer
                            // createSession already owns the camera,
                            // so this stale fallback session must not
                            // start a preview or take the still on it.
                            // Close it first -- an orphan session holds
                            // its Surfaces -- then return.
                            if (fallbackGeneration != sessionGeneration) {
                                try { session.close(); }
                                catch (Throwable ignored) { }
                                return;
                            }
                            captureSession = session;
                            if (fallbackPreviewSurface != null) {
                                startPreview(fallbackPreviewSurface);
                            }
                            doStillCapture(session);
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession session) {
                            // Phase 6 (v1 audit S-02): same guard as
                            // the normal path's onConfigureFailed -- a
                            // stale build's failure must not report a
                            // failure for a session nobody owns any
                            // more.
                            if (fallbackGeneration != sessionGeneration) return;
                            reportCaptureFailure("拍摄失败：预览尺寸重试也未通过。");
                        }
                    }, cameraHandler);
        } catch (CameraAccessException e) {
            reportCaptureFailure("拍摄失败：" + e.getMessage());
        } catch (Throwable t) {
            reportCaptureFailure("拍摄失败：" + t.getMessage());
        }
    }

    /**
     * Phase 6: the fallback still size -- the largest JPEG output at
     * or below the preview size (a size the HAL has already accepted
     * for this lens), else the preview size itself.
     */
    private Size fallbackStillSize() {
        if (previewSize == null) return null;
        try {
            if (characteristics != null) {
                final StreamConfigurationMap map = characteristics.get(
                        CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (map != null) {
                    final Size[] jpegSizes =
                            map.getOutputSizes(ImageFormat.JPEG);
                    final long cap = (long) previewSize.getWidth()
                            * previewSize.getHeight();
                    Size best = null;
                    if (jpegSizes != null) {
                        for (Size s : jpegSizes) {
                            final long a = (long) s.getWidth() * s.getHeight();
                            if (a > cap) continue;
                            if (best == null || a > (long) best.getWidth()
                                    * best.getHeight()) best = s;
                        }
                    }
                    if (best != null) return best;
                }
            }
        } catch (Throwable ignored) {
            // The map could not be read; the preview size is the
            // documented fallback, and it is a size the HAL has already
            // accepted for this lens.
            android.util.Log.w("CameraActivity",
                    "fallback still size: JPEG sizes unreadable, using preview size");
        }
        return previewSize;
    }

    /**
     * Phase 6: restore the normal session after a fallback still. The
     * fallback session only carries the preview and a preview-size
     * JPEG reader, so leaving it in place would silently cost the
     * next shot its RAW and its full size. Runs on the UI thread
     * (createSession touches the preview view). A no-op when no
     * fallback session exists.
     */
    private void restoreNormalSessionAfterFallback() {
        if (fallbackStillReader == null) return;
        try { fallbackStillReader.close(); } catch (Throwable ignored) { }
        fallbackStillReader = null;
        fallbackStillNoZoom = false;
        if (cameraDevice == null) return;
        if (captureSession != null) {
            try { captureSession.close(); } catch (Throwable ignored) { }
            captureSession = null;
        }
        if (previewSurface != null) {
            try { previewSurface.release(); } catch (Throwable ignored) { }
            previewSurface = null;
        }
        createSession();
    }

    /** Phase 6 orientation: the JPEG_ORIENTATION for a still -- the
     *  clockwise rotation to apply to the stored pixels for correct
     *  display. The formula is unchanged from the Camera2Basic
     *  sample; only the input changed: the display rotation used to
     *  come from the display, which is always ROTATION_0 on this
     *  portrait-locked page, so a sideways phone still got the
     *  portrait value. It now comes from the OrientationEventListener
     *  bucket (see onDeviceOrientationChanged): the listener value
     *  grows counter-clockwise from natural, so the display rotation
     *  is (360 - bucket) % 360.
     *
     *  <p>Hand-checked with sensorOrientation 90 (Xiaomi 15 rear):
     *  portrait (bucket 0) -> display 0 -> 90; landscape top-to-right
     *  (bucket 270) -> display 90 -> 0; upside-down portrait (bucket
     *  180) -> display 180 -> 270; landscape top-to-left (bucket 90)
     *  -> display 270 -> 180. If these ever come out mirrored, the
     *  (360 - bucket) mapping is backwards -- flip it. */
    private int jpegOrientation() {
        final int displayDeg = (360 - deviceOrientationBucket) % 360;
        if (frontFacing) {
            // Front camera: the rotation sense flips with the
            // mirror, so the angles add instead of subtract --
            // (sensorOrientation + deviceRotation) % 360, where
            // deviceRotation is the display rotation above. Hand-
            // checked with a typical front sensorOrientation of
            // 270: portrait (display 0) -> 270; landscape top-to-
            // right (bucket 270, display 90) -> 0; upside-down
            // (display 180) -> 90; landscape top-to-left (bucket
            // 90, display 270) -> 180. Rotation only, never a
            // mirror: the captured still is not mirrored, unlike
            // the preview. The DNG tag derives from this same
            // value (dngOrientationFor), so a front RAW still --
            // on the rare front camera that offers one -- agrees.
            return (sensorOrientation + displayDeg) % 360;
        }
        final int rotation;
        switch (displayDeg) {
            case 90: rotation = Surface.ROTATION_90; break;
            case 180: rotation = Surface.ROTATION_180; break;
            case 270: rotation = Surface.ROTATION_270; break;
            default: rotation = Surface.ROTATION_0; break;
        }
        return (ORIENTATIONS.get(rotation) + sensorOrientation + 270) % 360;
    }

    /** The ExifInterface orientation constant for a JPEG_ORIENTATION
     *  value, for DngCreator.setOrientation: both mean "the clockwise
     *  rotation to apply to the stored pixels for correct display", so
     *  the mapping is 1:1 by definition (0 NORMAL, 90 ROTATE_90, 180
     *  ROTATE_180, 270 ROTATE_270). */
    private static int dngOrientationFor(int jpegOrientation) {
        switch (jpegOrientation) {
            case 90: return ExifInterface.ORIENTATION_ROTATE_90;
            case 180: return ExifInterface.ORIENTATION_ROTATE_180;
            case 270: return ExifInterface.ORIENTATION_ROTATE_270;
            default: return ExifInterface.ORIENTATION_NORMAL;
        }
    }

    /** Phase 6 orientation: enable the device-orientation listener
     *  while the page is resumed (it feeds the capture orientation
     *  and the viewfinder direction indicator). Mirrors
     *  updateLevelSensor; a device with no orientation sensor simply
     *  never reports (canDetectOrientation false). */
    private void updateOrientationListener() {
        if (deviceOrientationListener == null) return;
        try {
            if (resumed
                    && deviceOrientationListener.canDetectOrientation()) {
                deviceOrientationListener.enable();
            } else {
                deviceOrientationListener.disable();
            }
        } catch (Throwable ignored) {
        }
    }

    /** One OrientationEventListener reading: bucket it to 0/90/180/270
     *  with a 10° dead band at the boundaries (a switch needs the raw
     *  angle within 35° of the new centre -- entering 90° takes 55°,
     *  leaving it takes 35°, so the bucket cannot flicker), keep the
     *  last bucket when the device is flat or the reading is unknown,
     *  and drive the viewfinder indicator from the same bucket the
     *  capture reads. The first valid reading is taken at once, so
     *  the indicator is right from the start. */
    private void onDeviceOrientationChanged(int orientation) {
        if (orientation == OrientationEventListener.ORIENTATION_UNKNOWN) return;
        final int candidate = ((orientation + 45) / 90 % 4) * 90;
        if (!orientationBucketInit) {
            deviceOrientationBucket = candidate;
            orientationBucketInit = true;
            updateDirectionIndicator();
            updateLevelBucket();
            return;
        }
        if (candidate == deviceOrientationBucket) return;
        if (angularDistance(orientation, candidate) > 35) return;
        deviceOrientationBucket = candidate;
        updateDirectionIndicator();
        updateLevelBucket();
    }

    /** fix108: the level baseline follows the same orientation
     *  bucket as the capture orientation and the direction
     *  indicator -- one judgment, three readers. */
    private void updateLevelBucket() {
        if (overlayView != null) {
            overlayView.setOrientationBucket(deviceOrientationBucket);
        }
    }

    /** The shortest angular distance between two headings (0-180). */
    private static int angularDistance(int a, int b) {
        final int d = Math.abs(a - b) % 360;
        return d > 180 ? 360 - d : d;
    }

    /** Point the viewfinder direction indicator at the finished
     *  photo's "up" -- and anchor it to the edge that is currently
     *  up. fix108: the indicator no longer sits fixed at top-centre
     *  rotating in place (in landscape it stayed on the portrait top
     *  edge, and in upright portrait it overlapped the film badge).
     *  It now anchors at the centre of the up edge: top in upright
     *  portrait (pushed 56 dp down to clear the badge row), right
     *  edge when the phone's top points right (bucket 270), bottom
     *  edge upside-down (bucket 180, 56 dp up to clear the status
     *  pill row), left edge when the top points left (bucket 90).
     *  The triangle's rotation mapping is unchanged (the same bucket
     *  the capture orientation reads -- 0 tip up, 90 tip right, 180
     *  tip down, 270 tip left -- so the apex always points at the
     *  edge the indicator sits on). Posted to the UI thread; the
     *  listener may arrive off it. */
    private void updateDirectionIndicator() {
        final int bucket = deviceOrientationBucket;
        final int target = (360 - bucket) % 360;
        runOnUiThread(() -> {
            if (directionIndicator == null) return;
            final int edgeClear = dp(56);
            final int sideClear = dp(12);
            final FrameLayout.LayoutParams lp;
            switch (bucket) {
                case 270: // landscape, phone top to the right: right edge
                    lp = new FrameLayout.LayoutParams(-2, -2,
                            Gravity.RIGHT | Gravity.CENTER_VERTICAL);
                    lp.rightMargin = sideClear;
                    break;
                case 180: // upside-down portrait: bottom edge
                    lp = new FrameLayout.LayoutParams(-2, -2,
                            Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
                    lp.bottomMargin = edgeClear;
                    break;
                case 90: // landscape, phone top to the left: left edge
                    lp = new FrameLayout.LayoutParams(-2, -2,
                            Gravity.LEFT | Gravity.CENTER_VERTICAL);
                    lp.leftMargin = sideClear;
                    break;
                case 0: // upright portrait: top edge, below the badge
                default:
                    lp = new FrameLayout.LayoutParams(-2, -2,
                            Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                    lp.topMargin = edgeClear;
                    break;
            }
            directionIndicator.setLayoutParams(lp);
            directionIndicator.setDirectionRotation(target);
        });
    }

    private final CameraCaptureSession.CaptureCallback stillCallback =
            new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureCompleted(CameraCaptureSession session,
                                               CaptureRequest request,
                                               TotalCaptureResult result) {
                    // Phase 6 lens diagnosis: which physical lens the
                    // still actually used, at which size and format --
                    // H2 is a still at the logical camera's max size
                    // silently staying on the main lens because the
                    // telephoto cannot take that size.
                    final ImageReader sr = stillReader();
                    lensDiag("still facing="
                            + (frontFacing ? "FRONT" : "BACK")
                            + " zoom=" + lensDiagZoomLabel(zoomFactor)
                            + " ratio=" + zoomFactor
                            + " target=" + lensDiagTargetId(zoomFactor)
                            + " active=" + lensDiagActiveId(result)
                            + " raw=" + captureStillRaw
                            + " size=" + (sr == null ? "?"
                            : sr.getWidth() + "x" + sr.getHeight()));
                    if (!captureStillRaw) return;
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
                    if (!tryRawToJpegFallback(session)) {
                        reportCaptureFailure(
                                "拍摄失败（" + failure.getReason() + "）。");
                    }
                }
            };

    private final ImageReader.OnImageAvailableListener readerListener =
            new ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(ImageReader reader) {
                    final Image image = reader.acquireLatestImage();
                    if (image == null) return;
                    // The DNG path belongs to the RAW reader only; the
                    // JPEG reader (zoomed shots, or a device without
                    // RAW) goes out as a JPEG.
                    final boolean rawReader = captureRaw
                            && (reader == captureReader
                            || (multiRawReader != null
                            && multiRawReader
                                    .getStreamInfoForImageReader(reader)
                                    != null));
                    if (rawReader && !captureStillRaw) {
                        // Late RAW frame after the JPEG fallback:
                        // the shot is already a JPEG; drop it.
                        image.close();
                        return;
                    }
                    if (rawReader) {
                        if (multiRawReader != null) {
                            final MultiResolutionStreamInfo info =
                                    multiRawReader
                                            .getStreamInfoForImageReader(reader);
                            if (info != null) {
                                stillRawPhysicalId =
                                        info.getPhysicalCameraId();
                            }
                        }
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
                        // Phase 6: the fallback still is consumed -- the
                        // preview-size session has served its purpose.
                        // Rebuild the normal session before the next
                        // shot, or every later shot in this visit stays
                        // a small JPEG. The image is already closed by
                        // writeJpeg, so closing the fallback reader now
                        // cannot lose it. Skipped when the page is going
                        // away (finish() is coming in the non-realistic
                        // path) -- createSession on a dead page is waste.
                        if (reader == fallbackStillReader) {
                            runOnUiThread(() -> {
                                if (!isFinishing() && !isDestroyed()) {
                                    restoreNormalSessionAfterFallback();
                                }
                            });
                        }
                    }
                }
            };

    private void writeDng(Image image, TotalCaptureResult result) {
        final File out = captureTarget != null ? captureTarget : new File(getCacheDir(),
                "phase1-capture-" + System.currentTimeMillis() + ".dng");
        DngCreator creator = null;
        try {
            // Phase 6 Scheme A: the DNG's static metadata must describe
            // the sensor that captured the pixels (the active lens's,
            // not the logical camera's). Phase 6 orientation: the EXIF
            // orientation tag this file never had -- without it a
            // portrait DNG shows rotated -90° everywhere that displays
            // it as-is. The value was snapshotted in doStillCapture.
            // The DNG metadata must describe the physical lens
            // that captured the pixels (colour matrices, CFA,
            // black/white level, noise profile, focal, aperture),
            // not the logical camera: at a zoomed segment those
            // differ. Active id from the result, else the
            // multi-resolution reader's own naming. The physical
            // result is preferred when it carries exposure data.
            String activeId = stillRawPhysicalId;
            if (android.os.Build.VERSION.SDK_INT
                    >= android.os.Build.VERSION_CODES.P) {
                try {
                    final String id = result.get(CaptureResult
                            .LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID);
                    if (id != null) activeId = id;
                } catch (Throwable ignored) {
                }
            }
            CameraCharacteristics dngChars =
                    lensCharacteristicsFor(activeId);
            if (!pixelArrayMatches(dngChars, image)
                    && pixelArrayMatches(characteristics, image)) {
                dngChars = characteristics;
            }
            CaptureResult dngResult = result;
            if (activeId != null && android.os.Build.VERSION.SDK_INT
                    >= android.os.Build.VERSION_CODES.P) {
                try {
                    final java.util.Map<String, CaptureResult> physical =
                            result.getPhysicalCameraResults();
                    final CaptureResult pr = physical != null
                            ? physical.get(activeId) : null;
                    if (pr != null
                            && pr.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                                    != null
                            && pr.get(CaptureResult.SENSOR_SENSITIVITY)
                                    != null) {
                        dngResult = pr;
                    }
                } catch (Throwable ignored) {
                }
            }
            creator = new DngCreator(dngChars, dngResult);
            creator.setOrientation(stillDngOrientation);
            try (OutputStream os = new FileOutputStream(out)) {
                creator.writeImage(os, image);
            }
            patchDngDefaultCrop(out, activeId, image.getWidth(), dngChars);
            onCaptured(out);
        } catch (Throwable t) {
            out.delete();
            // Metadata/pixel mismatch on this lens: re-shoot as a
            // zoomed JPEG rather than losing the frame, and this
            // segment stops attempting RAW this visit.
            if (!tryRawToJpegFallback(captureSession)) {
                reportCaptureFailure("DNG 保存失败：" + t.getMessage());
            }
        } finally {
            image.close();
            if (creator != null) creator.close();
        }
    }

    /** True when the characteristics' pixel array is exactly the
     *  image's size -- the DNG header and the pixels agree. */
    private static boolean pixelArrayMatches(
            CameraCharacteristics c, Image image) {
        if (c == null || image == null) return false;
        try {
            final Size pixel = c.get(CameraCharacteristics
                    .SENSOR_INFO_PIXEL_ARRAY_SIZE);
            return pixel != null
                    && pixel.getWidth() == image.getWidth()
                    && pixel.getHeight() == image.getHeight();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Framing fidelity for a digitally cropped segment (2x on
     *  the main lens, a tele segment the HAL serves by cropping):
     *  the DNG keeps the full sensor frame -- that is the RAW
     *  ceiling -- and the preview's framing is written as the
     *  DNG default crop, in place, by patching the two tags
     *  DngCreator already wrote (50719/50720, LONG or SHORT x2).
     *  Segments on a lens's native field (ultra-wide, main, a
     *  real tele) need no patch: full frame IS the framing.
     *  Best-effort: any parse surprise leaves the file untouched. */
    private void patchDngDefaultCrop(File out, String activeId,
                                     int imageWidth,
                                     CameraCharacteristics dngChars) {
        try {
            // A HAL that already delivered a cropped RAW frame
            // (image narrower than the sensor) has the framing in
            // the pixels; patching would crop twice.
            if (dngChars != null) {
                final Size pixel = dngChars.get(CameraCharacteristics
                        .SENSOR_INFO_PIXEL_ARRAY_SIZE);
                if (pixel != null
                        && imageWidth < pixel.getWidth() * 0.9f) return;
            }
            final Float equiv = activeId != null
                    ? lensDiagEquivById.get(activeId) : null;
            if (equiv == null || lensDiagRefFocal <= 0f) return;
            final float nativeRatio = equiv / lensDiagRefFocal;
            if (nativeRatio <= 0f) return;
            final float digitalCrop = stillZoomRatio / nativeRatio;
            if (digitalCrop <= 1.02f) return;
            try (java.io.RandomAccessFile raf =
                         new java.io.RandomAccessFile(out, "rw")) {
                final byte[] header = new byte[8];
                raf.readFully(header);
                final boolean little = header[0] == 'I' && header[1] == 'I';
                if (!little && !(header[0] == 'M' && header[1] == 'M')) return;
                if (readShort(header, 2, little) != 42) return;
                final long ifd0 = readInt(header, 4, little);
                raf.seek(ifd0);
                final byte[] countBytes = new byte[2];
                raf.readFully(countBytes);
                final int count = readShort(countBytes, 0, little);
                long originPos = -1;
                long sizePos = -1;
                int originType = 0;
                int sizeType = 0;
                final byte[] entry = new byte[12];
                for (int i = 0; i < count; i++) {
                    raf.seek(ifd0 + 2 + (long) i * 12);
                    raf.readFully(entry);
                    final int tag = readShort(entry, 0, little);
                    if (tag != 50719 && tag != 50720) continue;
                    final int type = readShort(entry, 2, little);
                    final long n = readInt(entry, 4, little);
                    if (n != 2 || (type != 3 && type != 4)) continue;
                    // 2 LONGs live at the offset; 2 SHORTs inline.
                    final long valuePos = type == 4
                            ? readInt(entry, 8, little)
                            : ifd0 + 2 + (long) i * 12 + 8;
                    if (tag == 50719) {
                        originPos = valuePos;
                        originType = type;
                    } else {
                        sizePos = valuePos;
                        sizeType = type;
                    }
                }
                if (originPos < 0 || sizePos < 0) return;
                final long[] origin = readPair(raf, originPos, originType, little);
                final long[] size = readPair(raf, sizePos, sizeType, little);
                if (origin == null || size == null
                        || size[0] <= 0 || size[1] <= 0) return;
                long w = Math.round(size[0] / digitalCrop) & ~1L;
                long h = Math.round(size[1] / digitalCrop) & ~1L;
                if (w < 16 || h < 16) return;
                final long x = (origin[0]
                        + (size[0] - w) / 2) & ~1L;
                final long y = (origin[1]
                        + (size[1] - h) / 2) & ~1L;
                writePair(raf, originPos, originType, little, x, y);
                writePair(raf, sizePos, sizeType, little, w, h);
                lensDiag("dng default crop patched digitalCrop="
                        + digitalCrop + " crop=" + x + "," + y
                        + " " + w + "x" + h);
            }
        } catch (Throwable t) {
            lensDiag("dng crop patch skipped: " + t.getMessage());
        }
    }

    private static int readShort(byte[] b, int off, boolean little) {
        return little
                ? (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8)
                : ((b[off] & 0xff) << 8) | (b[off + 1] & 0xff);
    }

    private static long readInt(byte[] b, int off, boolean little) {
        long v = 0;
        if (little) {
            for (int i = 3; i >= 0; i--) v = (v << 8) | (b[off + i] & 0xff);
        } else {
            for (int i = 0; i < 4; i++) v = (v << 8) | (b[off + i] & 0xff);
        }
        return v;
    }

    private static long[] readPair(java.io.RandomAccessFile raf,
                                   long pos, int type, boolean little)
            throws java.io.IOException {
        final byte[] buf = new byte[type == 4 ? 8 : 4];
        raf.seek(pos);
        raf.readFully(buf);
        if (type == 4) {
            return new long[]{readInt(buf, 0, little),
                    readInt(buf, 4, little)};
        }
        return new long[]{readShort(buf, 0, little),
                readShort(buf, 2, little)};
    }

    private static void writePair(java.io.RandomAccessFile raf,
                                  long pos, int type, boolean little,
                                  long a, long b)
            throws java.io.IOException {
        final byte[] buf = new byte[type == 4 ? 8 : 4];
        if (type == 4) {
            putInt(buf, 0, a, little);
            putInt(buf, 4, b, little);
        } else {
            putShort(buf, 0, (int) a, little);
            putShort(buf, 2, (int) b, little);
        }
        raf.seek(pos);
        raf.write(buf);
    }

    private static void putShort(byte[] buf, int off, int v,
                                 boolean little) {
        if (little) {
            buf[off] = (byte) v;
            buf[off + 1] = (byte) (v >> 8);
        } else {
            buf[off] = (byte) (v >> 8);
            buf[off + 1] = (byte) v;
        }
    }

    private static void putInt(byte[] buf, int off, long v,
                               boolean little) {
        if (little) {
            for (int i = 0; i < 4; i++) buf[off + i] = (byte) (v >> (8 * i));
        } else {
            for (int i = 0; i < 4; i++) {
                buf[off + i] = (byte) (v >> (8 * (3 - i)));
            }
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
        stillLanded = true;
        // The still has landed: drop the screen fill light (a no-op
        // on the rear camera) and re-issue the preview so the capped
        // exposure can re-engage in the dark. Realistic rolls shoot
        // front exactly like rear -- the frame records the same way.
        hideScreenFill();
        if (realisticMode) {
            // Blind shooting: record the frame, buzz + click, and stop.
            // No render, no album, no preview popup -- the original stays
            // in the roll's private directory until developing.
            try {
                FilmRollStore.recordShot(this, capture.getAbsolutePath());
                playShutterFeedback();
                runOnUiThread(() -> {
                    rendering = false;
                    shutterView.setEnabled(true);
                    refreshPreview();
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
                // After a process death the camera page can be restored
                // without MainActivity ever binding the engine; build it
                // here instead of failing the shot with "未就绪".
                if (!FilmRenderService.isBound()) {
                    runOnUiThread(() -> setStatus("正在准备渲染引擎…"));
                    FilmRenderService.ensureBound(CameraActivity.this);
                }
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
                    // Linkage: hand the finished photo back with the film
                    // and paper it was shot on, so the home editor adopts
                    // them instead of filing the shot as a fresh original.
                    final Intent result = new Intent();
                    result.putExtra(EXTRA_FINISHED_URI, finished.toString());
                    result.putExtra(EXTRA_FILM, selectedFilm);
                    result.putExtra(EXTRA_PAPER, selectedPaper);
                    result.putExtra(EXTRA_PAPER_AUTO,
                            FilmRollStore.isPaperAuto(this));
                    setResult(RESULT_OK, result);
                    finish();
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    setStatus("渲染失败：" + t.getMessage());
                    Toast.makeText(getApplicationContext(),
                            "渲染失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
                    rendering = false;
                    shutterView.setEnabled(true);
                });
            }
        }, "phase1-render").start();
    }

    private void reportCaptureFailure(final String message) {
        hideScreenFill();
        runOnUiThread(() -> {
            // Phase 6: a failed shot on the fallback session must not
            // leave the preview-size session in place for the next
            // shot. A no-op when no fallback session exists.
            if (!isFinishing() && !isDestroyed()) {
                restoreNormalSessionAfterFallback();
            }
            setStatus(message);
            Toast.makeText(getApplicationContext(), message, Toast.LENGTH_LONG).show();
            rendering = false;
            shutterView.setEnabled(true);
        });
    }

    private void showErrorAndFinish(final String message) {
        runOnUiThread(() -> {
            Toast.makeText(getApplicationContext(), message, Toast.LENGTH_LONG).show();
            finish();
        });
    }
}
