package app.spektralab;

import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.camera2.CameraMetadata;

/**
 * Phase 2 detail pass: the camera page's shooting controls, persisted.
 *
 * <p>One small SharedPreferences file ("film_camera") holds everything the
 * camera page lets the user set: exposure compensation, flash, white
 * balance, metering mode, shutter speed, ISO, and which of the three rear
 * lenses (wide / main / tele) is in use. The film and the engine live in
 * FilmRollStore's film preset (the stock id carries the engine: a "fotu:"
 * prefix is Fotufilm, anything else is SpektraLab), so this class does not
 * duplicate them.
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
    private static final String KEY_LENS = "lens";
    /** Phase 3: viewfinder aids and capture feel. */
    private static final String KEY_GRID = "grid";
    private static final String KEY_LEVEL = "level";
    private static final String KEY_FAST_CAPTURE = "fast_capture";
    /** Phase 3: the last finished photo's album Uri, for the bottom deck's
     *  thumbnail window. Null until the first normal-mode shot. */
    private static final String KEY_LAST_FINISHED_URI = "last_finished_uri";
    /** Phase 3 (polish): finished shots, for the roll window's count badge. */
    private static final String KEY_SHOT_COUNT = "shot_count";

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

    /** Lens buckets. */
    public static final String LENS_WIDE = "wide";
    public static final String LENS_MAIN = "main";
    public static final String LENS_TELE = "tele";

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

    /** ISO values the button cycles through. CameraActivity filters these
     *  against SENSOR_INFO_SENSITIVITY_RANGE. */
    public static final int[] ISO_OPTIONS = {50, 100, 200, 400, 800, 1600, 3200, 6400};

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

    public static String getLens(Context context) {
        return prefs(context).getString(KEY_LENS, LENS_MAIN);
    }

    public static void setLens(Context context, String lens) {
        prefs(context).edit().putString(KEY_LENS, lens).apply();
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

    public static String lensLabel(String lens) {
        if (LENS_WIDE.equals(lens)) return "广";
        if (LENS_TELE.equals(lens)) return "长";
        return "主";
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
