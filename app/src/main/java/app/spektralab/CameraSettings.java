package app.spektralab;

import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.camera2.CameraMetadata;

/**
 * The camera page's shooting controls, persisted.
 *
 * <p>One small SharedPreferences file ("film_camera") holds everything the
 * camera page lets the user set: exposure compensation, flash, white
 * balance, metering mode, shutter speed, ISO, and the zoom ratio. The
 * film and the engine live in FilmRollStore's film preset (the stock id
 * carries the engine: a "fotu:" prefix is Fotufilm, anything else is
 * SpektraLab), so this class does not duplicate them.
 *
 * <p>Zoom (Material You, Google Camera style): there are no wide/main/
 * tele buckets any more. The page always opens the one logical rear
 * camera (CDD primary, lowest numeric rear id) and zooms it with
 * SCALER_CROP_REGION; the HAL switches physical lenses when the crop
 * matches a lens's field of view. The stored zoom is the ratio to the
 * main lens (1.0 = 1x); the available ratios come from the logical
 * camera's focal lengths.
 *
 * <p>Values are plain and safe to read on any thread: every getter takes a
 * Context and returns a default when nothing was stored. "Auto" is -1 for
 * shutter (nanoseconds) and ISO, and 0 for exposure compensation (which has
 * no auto -- it is a delta on top of auto exposure).
 */
public final class CameraSettings {

    private static final String PREFS = "film_camera";

    private static final String KEY_EV = "ev";
    private static final String KEY_FLASH = "flash";
    private static final String KEY_WB = "wb";
    private static final String KEY_METERING = "metering";
    private static final String KEY_SHUTTER_NS = "shutter_ns";
    private static final String KEY_ISO = "iso";
    /** Zoom ratio to the main lens (1.0 = 1x). Google Camera style: the
     *  page always uses the logical rear camera and zooms it. */
    private static final String KEY_ZOOM_RATIO = "zoom_ratio";
    /** Phase 3: viewfinder aids and capture feel. */
    private static final String KEY_GRID = "grid";
    private static final String KEY_LEVEL = "level";
    private static final String KEY_FAST_CAPTURE = "fast_capture";
    /** Phase 3: the last finished photo's album Uri, for the bottom deck's
     *  thumbnail window. Null until the first normal-mode shot. */
    private static final String KEY_LAST_FINISHED_URI = "last_finished_uri";
    /** Phase 3 (polish): finished shots, for the roll window's count badge. */
    private static final String KEY_SHOT_COUNT = "shot_count";
    /** Phase 4: the mechanical shutter sound (on/off + timbre). */
    private static final String KEY_SHUTTER_SOUND = "shutter_sound";
    private static final String KEY_SHUTTER_TIMBRE = "shutter_timbre";
    /** Focus: AF (continuous/auto) or MF (manual distance). */
    private static final String KEY_FOCUS_MODE = "focus_mode";
    /** Manual-focus distance in diopters (0 = infinity). */
    private static final String KEY_FOCUS_DIOPTERS = "focus_diopters";

    /** Focus mode: AF (continuous/auto) or MF (manual distance). */
    public static final int FOCUS_AUTO = 0;
    public static final int FOCUS_MANUAL = 1;
    /** Phase 4 (weather-develop): auto scene film pick. Off by default:
     *  a recommendation must never move the film without being asked. */
    private static final String KEY_SCENE_AUTO = "scene_auto";

    /** Phase 5 (defects): film-defect overlay switches, all off by
     *  default -- an existing render must not change until the user
     *  opts in -- plus one shared intensity (0-100, default 60). */
    private static final String KEY_DEFECT_LEAK = "defect_light_leak";
    private static final String KEY_DEFECT_SCRATCHES = "defect_scratches";
    private static final String KEY_DEFECT_DUST = "defect_dust";
    private static final String KEY_DEFECT_INTENSITY = "defect_intensity";
    /** Default defect intensity (percent) when the user never touched
     *  the slider. */
    public static final int DEFECT_INTENSITY_DEFAULT = 60;

    /** Manual-focus detents: 9 stops from nearest to infinity, spaced
     *  evenly in diopters (1/distance), so the lens moves evenly and
     *  the distance labels spread naturally (0.25m, 0.5m, 1m, 2m, ∞). */
    public static final int FOCUS_DETENTS = 9;

    /** Shutter-sound timbres, in the settings sheet's order: 0 = 清脆
     *  (roachpowder's click), 1 = 单反 (cabled_mess's film SLR), 2 =
     *  旁轴 (FenrirFangs's 1/100 s). All CC0, see docs/SHUTTER_SOUNDS.md
     *  for the sources. The file names are the res/raw/ names (no
     *  extension); they are resolved by name at runtime because this
     *  build does not generate R.java. */
    public static final String[] SHUTTER_TIMBRE_LABELS = {"清脆", "单反", "旁轴"};
    public static final String[] SHUTTER_TIMBRE_FILES = {
            "shutter_click_roachpowder", "shutter_slr_cabled_mess",
            "shutter_100th_fenrirfangs",
    };

    /** Grid modes (CameraOverlayView mirrors these constants). */
    public static final int GRID_OFF = 0;
    public static final int GRID_THIRDS = 1;
    public static final int GRID_GOLDEN = 2;

    /** Flash modes. */
    public static final int FLASH_OFF = 0;
    public static final int FLASH_AUTO = 1;
    public static final int FLASH_ON = 2;

    /** Metering modes. Camera2 has no metering-mode enum: these are realised
     *  with CONTROL_AE_REGIONS -- matrix is no override (the device's own
     *  full-frame metering), centre is a 50% centre rectangle, spot is a
     *  10% centre rectangle. */
    public static final int METERING_MATRIX = 0;
    public static final int METERING_CENTER = 1;
    public static final int METERING_SPOT = 2;

    /** "Auto" sentinels. */
    public static final long SHUTTER_AUTO = -1L;
    public static final int ISO_AUTO = -1;

    /** Manual exposure defaults when only one of the pair is set: 1/60 s and
     *  ISO 100. Camera2 manual mode needs both SENSOR_EXPOSURE_TIME and
     *  SENSOR_SENSITIVITY; leaving either unset is a half-manual request
     *  the sensor answers with its own default, silently. */
    public static final long DEFAULT_MANUAL_EXPOSURE_NS = 16_666_667L;
    public static final int DEFAULT_MANUAL_ISO = 100;

    /** Shutter speeds the button cycles through, fastest first (nanoseconds).
     *  CameraActivity filters these against the device's
     *  SENSOR_INFO_EXPOSURE_TIME_RANGE, so a phone that cannot do 1/8000
     *  never offers it. */
    public static final long[] SHUTTER_OPTIONS_NS = {
            125_000L, 250_000L, 500_000L, 1_000_000L, 2_000_000L,
            4_000_000L, 8_000_000L, 16_666_667L, 33_333_333L, 66_666_667L,
            125_000_000L, 250_000_000L, 500_000_000L, 1_000_000_000L,
            2_000_000_000L,
    };

    /** The shutter speeds the deck button cycles through, in the
     *  prototype's order (AUTO, 1/2000, 1/500, 1/125, 1/30, 1/8).
     *  CameraActivity filters these against the device's
     *  SENSOR_INFO_EXPOSURE_TIME_RANGE, so a phone that cannot do
     *  1/2000 never offers it. */
    public static final long[] SHUTTER_CYCLE_NS = {
            SHUTTER_AUTO, 500_000L, 2_000_000L, 8_000_000L,
            33_333_333L, 125_000_000L,
    };

    /** ISO values the button cycles through. CameraActivity filters these
     *  against SENSOR_INFO_SENSITIVITY_RANGE. */
    public static final int[] ISO_OPTIONS = {50, 100, 200, 400, 800, 1600, 3200, 6400};

    /** Exposure-compensation steps the slider snaps to (EV). The
     *  asymmetric steps are the prototype's: finer near zero, coarser
     *  at the ends. */
    public static final float[] EV_STEPS = {
            -2.0f, -1.7f, -1.5f, -1.2f, -0.9f, -0.6f, -0.3f, 0.0f,
            0.3f, 0.6f, 0.9f, 1.2f, 1.5f, 1.8f, 2.0f,
    };

    /** Exposure-compensation steps the button cycles through (EV). */
    public static final float[] EV_OPTIONS = {
            -2.0f, -1.5f, -1.0f, -0.5f, 0.0f, 0.5f, 1.0f, 1.5f, 2.0f,
    };

    /** White-balance modes the button cycles through, in the order shown.
     *  CameraActivity filters these against CONTROL_AWB_AVAILABLE_MODES. */
    public static final int[] WB_OPTIONS = {
            CameraMetadata.CONTROL_AWB_MODE_AUTO,
            CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT,
            CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT,
            CameraMetadata.CONTROL_AWB_MODE_SHADE,
            CameraMetadata.CONTROL_AWB_MODE_TWILIGHT,
            CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT,
            CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT,
    };

    private CameraSettings() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static float getEv(Context context) {
        return prefs(context).getFloat(KEY_EV, 0f);
    }

    public static void setEv(Context context, float ev) {
        prefs(context).edit().putFloat(KEY_EV, ev).apply();
    }

    public static int getFlash(Context context) {
        return prefs(context).getInt(KEY_FLASH, FLASH_OFF);
    }

    public static void setFlash(Context context, int flash) {
        prefs(context).edit().putInt(KEY_FLASH, flash).apply();
    }

    public static int getWb(Context context) {
        return prefs(context).getInt(KEY_WB, CameraMetadata.CONTROL_AWB_MODE_AUTO);
    }

    public static void setWb(Context context, int wb) {
        prefs(context).edit().putInt(KEY_WB, wb).apply();
    }

    public static int getMetering(Context context) {
        return prefs(context).getInt(KEY_METERING, METERING_MATRIX);
    }

    public static void setMetering(Context context, int metering) {
        prefs(context).edit().putInt(KEY_METERING, metering).apply();
    }

    public static long getShutterNs(Context context) {
        return prefs(context).getLong(KEY_SHUTTER_NS, SHUTTER_AUTO);
    }

    public static void setShutterNs(Context context, long ns) {
        prefs(context).edit().putLong(KEY_SHUTTER_NS, ns).apply();
    }

    public static int getIso(Context context) {
        return prefs(context).getInt(KEY_ISO, ISO_AUTO);
    }

    public static void setIso(Context context, int iso) {
        prefs(context).edit().putInt(KEY_ISO, iso).apply();
    }

    /** Max ISO for the capped auto-exposure strategy (see
     *  CameraActivity.cappedAutoExposure): the auto ISO never goes
     *  above this, whatever the HAL would do to hold the shutter.
     *  1600 / 3200 / 6400, default 6400. */
    private static final String KEY_MAX_ISO = "max_iso";
    public static final int[] MAX_ISO_OPTIONS = {1600, 3200, 6400};
    public static final int MAX_ISO_DEFAULT = 6400;

    /** The stored max ISO, or the default when nothing (or an
     *  unrecognised value) was stored. */
    public static int getMaxIso(Context context) {
        final int v = prefs(context).getInt(KEY_MAX_ISO, MAX_ISO_DEFAULT);
        for (int o : MAX_ISO_OPTIONS) if (o == v) return v;
        return MAX_ISO_DEFAULT;
    }

    public static void setMaxIso(Context context, int iso) {
        prefs(context).edit().putInt(KEY_MAX_ISO, iso).apply();
    }

    /** Whether a value is one of the offered max-ISO options. */
    public static boolean isValidMaxIso(int iso) {
        for (int o : MAX_ISO_OPTIONS) if (o == iso) return true;
        return false;
    }

    /** Zoom ratio to the main lens (1.0 = 1x). */
    public static float getZoomRatio(Context context) {
        return prefs(context).getFloat(KEY_ZOOM_RATIO, 1f);
    }

    public static void setZoomRatio(Context context, float ratio) {
        prefs(context).edit().putFloat(KEY_ZOOM_RATIO, ratio).apply();
    }

    /** Phase 3: viewfinder grid mode (0 off, 1 thirds, 2 golden ratio). */
    public static int getGrid(Context context) {
        return prefs(context).getInt(KEY_GRID, GRID_OFF);
    }

    public static void setGrid(Context context, int grid) {
        prefs(context).edit().putInt(KEY_GRID, grid).apply();
    }

    /** Phase 3: the level indicator on the viewfinder. */
    public static boolean getLevel(Context context) {
        return prefs(context).getBoolean(KEY_LEVEL, false);
    }

    public static void setLevel(Context context, boolean level) {
        prefs(context).edit().putBoolean(KEY_LEVEL, level).apply();
    }

    /** Phase 4 (weather-develop): apply the scene recommendation once
     *  when the camera page opens. Off by default. */
    public static boolean isSceneAuto(Context context) {
        return prefs(context).getBoolean(KEY_SCENE_AUTO, false);
    }

    public static void setSceneAuto(Context context, boolean auto) {
        prefs(context).edit().putBoolean(KEY_SCENE_AUTO, auto).apply();
    }

    /** Phase 5 (defects): the three overlay switches. All default off,
     *  so enabling a defect is always an explicit user choice. */
    public static boolean isDefectLightLeak(Context context) {
        return prefs(context).getBoolean(KEY_DEFECT_LEAK, false);
    }

    public static void setDefectLightLeak(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_DEFECT_LEAK, on).apply();
    }

    public static boolean isDefectScratches(Context context) {
        return prefs(context).getBoolean(KEY_DEFECT_SCRATCHES, false);
    }

    public static void setDefectScratches(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_DEFECT_SCRATCHES, on).apply();
    }

    public static boolean isDefectDust(Context context) {
        return prefs(context).getBoolean(KEY_DEFECT_DUST, false);
    }

    public static void setDefectDust(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_DEFECT_DUST, on).apply();
    }

    /** Phase 5 (defects): shared intensity, 0-100, clamped on read. */
    public static int getDefectIntensity(Context context) {
        final int v = prefs(context).getInt(KEY_DEFECT_INTENSITY,
                DEFECT_INTENSITY_DEFAULT);
        return Math.max(0, Math.min(100, v));
    }

    public static void setDefectIntensity(Context context, int intensity) {
        prefs(context).edit().putInt(KEY_DEFECT_INTENSITY,
                Math.max(0, Math.min(100, intensity))).apply();
    }

    /** Phase 3: fast capture -- skip the shutter press animation and the
     *  film-switch slide, so the capture path starts at once. */
    public static boolean getFastCapture(Context context) {
        return prefs(context).getBoolean(KEY_FAST_CAPTURE, false);
    }

    public static void setFastCapture(Context context, boolean fast) {
        prefs(context).edit().putBoolean(KEY_FAST_CAPTURE, fast).apply();
    }

    /** Phase 3 (polish): finished shots, for the roll window's count
     *  badge ("1张"). Persisted, so the badge survives reopening. */
    public static int getShotCount(Context context) {
        return prefs(context).getInt(KEY_SHOT_COUNT, 0);
    }

    public static void setShotCount(Context context, int count) {
        prefs(context).edit().putInt(KEY_SHOT_COUNT, count).apply();
    }

    /** Phase 4: the mechanical shutter sound. On by default. */
    public static boolean getShutterSound(Context context) {
        return prefs(context).getBoolean(KEY_SHUTTER_SOUND, true);
    }

    public static void setShutterSound(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_SHUTTER_SOUND, on).apply();
    }

    /** Phase 4: the shutter-sound timbre (0 清脆, 1 单反, 2 旁轴). */
    public static int getShutterTimbre(Context context) {
        return prefs(context).getInt(KEY_SHUTTER_TIMBRE, 0);
    }

    public static void setShutterTimbre(Context context, int timbre) {
        prefs(context).edit().putInt(KEY_SHUTTER_TIMBRE, timbre).apply();
    }

    /** Focus mode: AF (continuous/auto) or MF (manual distance). */
    public static int getFocusMode(Context context) {
        return prefs(context).getInt(KEY_FOCUS_MODE, FOCUS_AUTO);
    }

    public static void setFocusMode(Context context, int mode) {
        prefs(context).edit().putInt(KEY_FOCUS_MODE, mode).apply();
    }

    /** Stored manual-focus distance in diopters (0 = infinity). */
    public static float getFocusDiopters(Context context) {
        return prefs(context).getFloat(KEY_FOCUS_DIOPTERS, 0f);
    }

    public static void setFocusDiopters(Context context, float diopters) {
        prefs(context).edit().putFloat(KEY_FOCUS_DIOPTERS, diopters).apply();
    }

    /** Diopters for a detent index: 0 = nearest (minFocus), last =
     *  infinity (0). Returns 0 when the lens cannot focus manually. */
    public static float focusDioptersForIndex(int index, float minFocus) {
        if (minFocus <= 0f) return 0f;
        final int last = FOCUS_DETENTS - 1;
        final int clamped = Math.max(0, Math.min(last, index));
        return minFocus * (last - clamped) / (float) last;
    }

    /** Detent index for a diopter value (nearest stop). */
    public static int focusIndexForDiopters(float diopters, float minFocus) {
        if (minFocus <= 0f) return FOCUS_DETENTS - 1;
        final float clamped = Math.max(0f, Math.min(minFocus, diopters));
        final int last = FOCUS_DETENTS - 1;
        return last - Math.round(clamped / minFocus * last);
    }

    /** "∞" / "0.25m" / "2.0m": the manual-focus distance label. */
    public static String focusDistanceLabel(float diopters) {
        if (diopters <= 0.01f) return "∞";
        final float meters = 1f / diopters;
        if (meters < 1f) {
            return String.format(java.util.Locale.US, "%.2fm", meters);
        }
        return String.format(java.util.Locale.US, "%.1fm", meters);
    }

    /** Phase 3: the last finished photo's album Uri (string), or null. */
    public static String getLastFinishedUri(Context context) {
        return prefs(context).getString(KEY_LAST_FINISHED_URI, null);
    }

    public static void setLastFinishedUri(Context context, String uri) {
        prefs(context).edit().putString(KEY_LAST_FINISHED_URI, uri).apply();
    }

    /** True when either half of manual exposure is set: both are then sent
     *  explicitly (see DEFAULT_MANUAL_*). */
    public static boolean isManual(Context context) {
        return getShutterNs(context) != SHUTTER_AUTO || getIso(context) != ISO_AUTO;
    }

    // ------------------------------------------------------------------ labels

    public static String flashLabel(int flash) {
        switch (flash) {
            case FLASH_AUTO:
                return "自动";
            case FLASH_ON:
                return "开";
            default:
                return "关";
        }
    }

    public static String meteringLabel(int metering) {
        switch (metering) {
            case METERING_CENTER:
                return "中央重点";
            case METERING_SPOT:
                return "点";
            default:
                return "矩阵";
        }
    }

    public static String wbLabel(int mode) {
        switch (mode) {
            case CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT:
                return "白炽灯";
            case CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT:
                return "荧光灯";
            case CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT:
                return "日光";
            case CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT:
                return "阴天";
            case CameraMetadata.CONTROL_AWB_MODE_TWILIGHT:
                return "黄昏";
            case CameraMetadata.CONTROL_AWB_MODE_SHADE:
                return "阴影";
            default:
                return "自动";
        }
    }

    /** Zoom ratio label, Google Camera style: "0.6×", "1×", "5×". */
    public static String zoomLabel(float ratio) {
        if (ratio <= 0f) return "1×";
        final float rounded = Math.round(ratio * 10f) / 10f;
        if (rounded == (int) rounded) return ((int) rounded) + "×";
        return String.format(java.util.Locale.US, "%.1f×", rounded);
    }

    /** "1/125", "1s", "2s". */
    public static String shutterLabel(long ns) {
        if (ns == SHUTTER_AUTO) return "自动";
        if (ns >= 1_000_000_000L) {
            final long s = ns / 1_000_000_000L;
            return s + "s";
        }
        final long denom = Math.round(1_000_000_000.0 / ns);
        return "1/" + denom;
    }

    public static String evLabel(float ev) {
        if (ev == 0f) return "±0";
        final String sign = ev > 0 ? "+" : "";
        return sign + String.format(java.util.Locale.US, "%.1f", ev);
    }
}
