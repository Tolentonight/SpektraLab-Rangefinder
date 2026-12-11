package app.spektralab;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.media.ExifInterface;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Random;

/**
 * Phase 5 (defects): deterministic film-defect overlay for finished
 * pictures -- light leak, scratches, dust. Pure Java / Canvas, applied
 * after the finished ARGB is exported (AGENT_RULES §1.2 explicitly
 * allows a post-render overlay; the spectral chain is never touched).
 *
 * <p>Determinism: every draw comes from one {@link Random} seeded by
 * the frame's stored seed (ShotFrame.seed, "rollId_frameIndex"). The
 * same frame re-developed with the same settings gets the same leak
 * position, angle and scratch layout, bit for bit in layout (the
 * pixels also depend on the render, which is itself deterministic for
 * the same original). A normal-mode shot has no roll, so its seed is
 * generated at render time ("solo-<millis>").
 *
 * <p>Restraint is the point: scratches are 1-2 px at alpha 28-60,
 *  dust is 1-3 px at alpha 30-70, and the leak covers at most about
 *  half the frame, never the whole photo. Nothing here is allowed to
 *  hide the subject.
 *
 * <p>Light leak, the real thing. Light gets in through a bad door seal
 *  or hinge gap, so a leak is <b>edge-anchored and partial</b>: a band
 *  along one edge or a wedge out of one corner, strongest at the edge
 *  and fading to nothing by mid-frame, with a near-white hot core that
 *  reddens outward -- orange, then red, then a magenta fringe -- because
 *  blue is absorbed first travelling through the film base. The same gap
 *  gives the same position on frame after frame of one roll, so the
 *  geometry (edge/corner, colour family) is fixed per roll and only the
 *  strength varies per frame; head frames (index 0-1, loading the roll)
 *  and tail frames (last 1-2, winding it back) leak harder, as a real
 *  roll does.
 *
 * <p>Implementation follows the research in
 *  {@code docs/PHASE5-DEFECTS.md}: no open-source Java/Canvas leak
 *  library exists (G'MIC's is C++ and texture-based, GPUImage's is
 *  OpenGL), so this is our own procedural leak. Colour stops follow the
 *  MIT-licensed shaders.com LightLeak component (hot {@code #fff3c4} →
 *  mid {@code #ff7a2f} → fringe magenta {@code #a63d8f}), used as a
 *  design reference, and the leak is composited with
 *  {@link PorterDuff.Mode#SCREEN} -- light added, never darkened -- on
 *  the software bitmap canvas. A uniform orange wash over the whole
 *  frame is the tell-tale fake; this never does that.
 *
 * <p>Memory (AGENT_RULES §2.2/§2.3): the overlay runs after the
 * session is closed and the engine pool is trimmed, so the defect
 * bitmap is the only large allocation alive. It is decoded mutable,
 * drawn on, re-encoded, and recycled in a finally -- never held
 * between frames, never two full-size bitmaps at once. If the overlay
 * itself fails (decode error, OOM), the finished JPEG is left
 * untouched and the photo ships without defects: losing a picture
 * over a cosmetic layer would be worse than shipping it clean.
 */
public final class FilmDefects {

    private static final String TAG = "FilmDefects";

    /** JPEG quality for the re-encode, matching FilmRenderService. */
    private static final int JPEG_QUALITY = 95;

    /** Leak colour stops, from the MIT-licensed shaders.com LightLeak
     *  component (design reference): near-white hot core at the edge,
     *  orange mid, magenta or deep-red fringe as it reddens outward. */
    private static final int LEAK_HOT = 0xFFFFF3C4;
    private static final int LEAK_ORANGE = 0xFFFF7A2F;
    private static final int LEAK_MAGENTA = 0xFFA63D8F;
    private static final int LEAK_DEEP_RED = 0xFFE63B3B;

    /** Leak alpha range (0-255) for the SCREEN paint: 60 (subtle) to
     *  180 (strong). Research starting point, tuned by eye. */
    private static final int LEAK_ALPHA_MIN = 60;
    private static final int LEAK_ALPHA_MAX = 180;
    /** Scratch alpha range: 28-60 (11-24% opacity). Was 10-26 -- a 1px
     *  line at 4% opacity is invisible on a real photo. */
    private static final int SCRATCH_ALPHA_MIN = 28;
    private static final int SCRATCH_ALPHA_RANGE = 32;
    /** Dust alpha range: 30-70 (12-27%). Was 12-30 -- same problem. */
    private static final int DUST_ALPHA_MIN = 30;
    private static final int DUST_ALPHA_RANGE = 40;

    private FilmDefects() {
    }

    /** The defect settings for one render: the three switches plus the
     *  one shared intensity (0-1). Read once per develop run, so every
     *  frame of a roll develops with the same settings (the same rule
     *  as the temperature profile). */
    public static final class Settings {
        public final boolean lightLeak;
        public final boolean scratches;
        public final boolean dust;
        /** Shared intensity, 0-1. */
        public final float intensity;

        public Settings(boolean lightLeak, boolean scratches, boolean dust,
                        float intensity) {
            this.lightLeak = lightLeak;
            this.scratches = scratches;
            this.dust = dust;
            this.intensity = Math.max(0f, Math.min(1f, intensity));
        }

        /** Read the current prefs. All switches default off. */
        public static Settings read(Context context) {
            return new Settings(
                    CameraSettings.isDefectLightLeak(context),
                    CameraSettings.isDefectScratches(context),
                    CameraSettings.isDefectDust(context),
                    CameraSettings.getDefectIntensity(context) / 100f);
        }

        /** True when at least one effect is switched on. */
        public boolean anyOn() {
            return lightLeak || scratches || dust;
        }
    }

    /**
     * Apply the defect overlay to a finished JPEG file, in place.
     *
     * @param jpeg       the exported JPEG; replaced by the defected
     *                   version on success, untouched on failure
     * @param seed       the frame's stored seed string
     *                   ("rollId_frameIndex"); null means "solo"
     * @param frameIndex the frame's index in its roll, or -1 when the
     *                   shot has no roll (normal mode: middle-frame
     *                   behaviour, no head/tail boost)
     * @param frameCount the roll's size, or 0 when there is no roll
     * @return true when defects were applied, false when all switches
     *         were off or the overlay failed (the file is still the
     *         clean finished JPEG either way)
     */
    /** Same, with explicit settings (the develop run's snapshot). */
    public static boolean applyToFile(File jpeg, Settings settings, String seed,
                                      int frameIndex, int frameCount) {
        if (jpeg == null || !jpeg.isFile()) return false;
        if (settings == null || !settings.anyOn()) return false;
        Bitmap bitmap = null;
        File reencoded = null;
        try {
            // Phase 6 (v1 audit S-09): size guard before the decode.
            // The defect bitmap is one more whole frame in ARGB_8888,
            // and a 50 MP finished JPEG decoded at full size is what
            // the OOM killer is waiting for. The budget is read from
            // /proc/meminfo so this method needs no Context (see
            // pixelBudget). Over budget: skip the overlay and ship
            // the clean file -- losing a picture over a cosmetic
            // layer would be worse than shipping it clean, and an
            // OOM here would lose the whole develop run, not just
            // the defects. There used to be a half-size tier here
            // (inSampleSize 2): it silently replaced the finished
            // file with a quarter-resolution copy and dropped all
            // EXIF, so the same roll could mix full-size and
            // half-size frames depending on instantaneous memory.
            // Deleted, never half-size again.
            final BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(jpeg.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                Log.w(TAG, "defect overlay: cannot read size, shipping clean");
                return false;
            }
            final long area = (long) bounds.outWidth * bounds.outHeight;
            final long budget = pixelBudget();
            if (budget >= 0 && area > budget) {
                Log.w(TAG, "defect overlay: frame " + bounds.outWidth + "x"
                        + bounds.outHeight + " over pixel budget " + budget
                        + ", shipping clean");
                return false;
            }
            final BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            opts.inMutable = true;
            bitmap = BitmapFactory.decodeFile(jpeg.getAbsolutePath(), opts);
            if (bitmap == null) {
                Log.w(TAG, "defect overlay: decode failed, shipping clean");
                return false;
            }
            bitmap = normalizeOrientation(jpeg, bitmap);
            if (bitmap == null) {
                Log.w(TAG, "defect overlay: orientation failed, shipping clean");
                return false;
            }
            drawDefects(bitmap, settings, seedLong(seed), seed,
                    frameIndex, frameCount);
            reencoded = new File(jpeg.getParentFile(),
                    "defects-" + System.currentTimeMillis() + ".jpg");
            try (FileOutputStream out = new FileOutputStream(reencoded)) {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG,
                        JPEG_QUALITY, out)) {
                    Log.w(TAG, "defect overlay: re-encode failed, shipping clean");
                    return false;
                }
            }
            // Phase 6 (v1 audit S-09): Bitmap.compress writes no EXIF
            // at all, so without this the defected file loses the
            // body, shutter, ISO and focal length the engine wrote.
            // Copy failure is non-fatal (see copyExif): the pixels
            // are fine, only the metadata is missing.
            copyExif(jpeg, reencoded);
            if (!reencoded.renameTo(jpeg)) {
                Log.w(TAG, "defect overlay: replace failed, shipping clean");
                return false;
            }
            reencoded = null; // renamed: it is the finished file now
            return true;
        } catch (Throwable t) {
            // Cosmetic layer only: never lose the picture over it.
            Log.w(TAG, "defect overlay failed, shipping clean: " + t.getMessage());
            return false;
        } finally {
            if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
            bitmap = null;
            if (reencoded != null) reencoded.delete();
        }
    }

    /** The pixel budget for the defect bitmap (see applyToFile), from
     *  /proc/meminfo's MemAvailable. -1 when it cannot be read: the
     *  caller then decodes with no limit (the guard is best-effort,
     *  and a missing meminfo file must not block a render). 0 when
     *  MemAvailable is at or below the reserve: the device is nearly
     *  out of memory, so no frame is affordable and the caller ships
     *  clean -- the guard must not disable itself exactly when it is
     *  needed most (v1 audit S-09: the old code returned 0 for both
     *  cases and the caller treated 0 as "no limit").
     *
     *  <p>The divisor is 8 B/px, not DeviceProbe's 100 B/px: this
     *  bitmap is ARGB_8888 (4 B/px) plus margin for the decode and
     *  the re-encode, and nothing else -- no GPU planes, no float
     *  buffers. The old 100 B/px denominator (the GPU pool's peak)
     *  made the budget ~25x stricter than the defect bitmap needs,
     *  so a 50 MP frame almost always fell into the deleted
     *  half-size tier on an 8 GB phone. */
    private static long pixelBudget() {
        try (java.io.BufferedReader r = new java.io.BufferedReader(
                new java.io.FileReader("/proc/meminfo"))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("MemAvailable:")) {
                    final String[] parts = line.split("\\s+");
                    if (parts.length >= 2) {
                        final long available =
                                Long.parseLong(parts[1]) * 1024L;
                        final long reserve = 1536L << 20; // 1.5 GiB
                        return Math.max(0, available - reserve) / 8L;
                    }
                    return -1;
                }
            }
        } catch (Throwable ignored) {
            Log.w(TAG, "defect overlay: /proc/meminfo unreadable, size guard skipped");
        }
        return -1;
    }

    /** EXIF tags copied from the finished JPEG to the re-encoded one
     *  (see copyExif). Deliberately no orientation: the pixels are
     *  already upright (see normalizeOrientation), so orientation is
     *  written as NORMAL separately. Also no image dimensions:
     *  normalizeOrientation can swap width and height, so the
     *  source's stored dimensions may no longer match the pixels;
     *  the file's own JPEG header is authoritative there. No
     *  thumbnail tags either: ExifInterface has no thumbnail copy
     *  API, and viewers regenerate the thumbnail. */
    private static final String[] EXIF_TAGS_TO_COPY = {
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME,
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME,
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_APERTURE_VALUE,
        ExifInterface.TAG_SHUTTER_SPEED_VALUE,
        ExifInterface.TAG_BRIGHTNESS_VALUE,
        ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
        ExifInterface.TAG_MAX_APERTURE_VALUE,
        ExifInterface.TAG_ISO_SPEED_RATINGS,
        ExifInterface.TAG_ISO,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_FLASH_ENERGY,
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_METERING_MODE,
        ExifInterface.TAG_EXPOSURE_PROGRAM,
        ExifInterface.TAG_EXPOSURE_MODE,
        ExifInterface.TAG_COLOR_SPACE,
        ExifInterface.TAG_LIGHT_SOURCE,
        ExifInterface.TAG_SENSING_METHOD,
        ExifInterface.TAG_SCENE_TYPE,
        ExifInterface.TAG_CUSTOM_RENDERED,
        ExifInterface.TAG_CONTRAST,
        ExifInterface.TAG_SATURATION,
        ExifInterface.TAG_SHARPNESS,
        ExifInterface.TAG_GAIN_CONTROL,
        ExifInterface.TAG_SCENE_CAPTURE_TYPE,
        ExifInterface.TAG_DIGITAL_ZOOM_RATIO,
        ExifInterface.TAG_EXPOSURE_INDEX,
        ExifInterface.TAG_SPECTRAL_SENSITIVITY,
        ExifInterface.TAG_FILE_SOURCE,
        ExifInterface.TAG_COMPONENTS_CONFIGURATION,
        ExifInterface.TAG_COMPRESSED_BITS_PER_PIXEL,
        ExifInterface.TAG_Y_CB_CR_COEFFICIENTS,
        ExifInterface.TAG_Y_CB_CR_SUB_SAMPLING,
        ExifInterface.TAG_Y_CB_CR_POSITIONING,
        ExifInterface.TAG_SUBJECT_DISTANCE,
        ExifInterface.TAG_SUBJECT_DISTANCE_RANGE,
        ExifInterface.TAG_SUBJECT_AREA,
        ExifInterface.TAG_SUBJECT_LOCATION,
        ExifInterface.TAG_FOCAL_PLANE_X_RESOLUTION,
        ExifInterface.TAG_FOCAL_PLANE_Y_RESOLUTION,
        ExifInterface.TAG_FOCAL_PLANE_RESOLUTION_UNIT,
        ExifInterface.TAG_OECF,
        ExifInterface.TAG_SPATIAL_FREQUENCY_RESPONSE,
        ExifInterface.TAG_DEVICE_SETTING_DESCRIPTION,
        ExifInterface.TAG_IMAGE_DESCRIPTION,
        ExifInterface.TAG_USER_COMMENT,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_COPYRIGHT,
        ExifInterface.TAG_MAKER_NOTE,
        ExifInterface.TAG_SOFTWARE,
        ExifInterface.TAG_X_RESOLUTION,
        ExifInterface.TAG_Y_RESOLUTION,
        ExifInterface.TAG_RESOLUTION_UNIT,
        ExifInterface.TAG_REFERENCE_BLACK_WHITE,
        ExifInterface.TAG_RELATED_SOUND_FILE,
        ExifInterface.TAG_INTEROPERABILITY_INDEX,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_GPS_PROCESSING_METHOD,
        ExifInterface.TAG_GPS_SATELLITES,
        ExifInterface.TAG_GPS_MEASURE_MODE,
        ExifInterface.TAG_GPS_SPEED,
        ExifInterface.TAG_GPS_SPEED_REF,
        ExifInterface.TAG_GPS_TRACK,
        ExifInterface.TAG_GPS_TRACK_REF,
        ExifInterface.TAG_GPS_IMG_DIRECTION,
        ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
        ExifInterface.TAG_GPS_DEST_LATITUDE,
        ExifInterface.TAG_GPS_DEST_LATITUDE_REF,
        ExifInterface.TAG_GPS_DEST_LONGITUDE,
        ExifInterface.TAG_GPS_DEST_LONGITUDE_REF,
        ExifInterface.TAG_GPS_DEST_BEARING,
        ExifInterface.TAG_GPS_DEST_BEARING_REF,
        ExifInterface.TAG_GPS_DEST_DISTANCE,
        ExifInterface.TAG_GPS_DEST_DISTANCE_REF,
        ExifInterface.TAG_GPS_DOP,
        ExifInterface.TAG_GPS_VERSION_ID,
        ExifInterface.TAG_GPS_MAP_DATUM,
        ExifInterface.TAG_GPS_AREA_INFORMATION,
        ExifInterface.TAG_GPS_DIFFERENTIAL,
        ExifInterface.TAG_GPS_STATUS,
    };

    /** Copy the capture EXIF from the finished JPEG to the re-encoded
     *  one. Bitmap.compress writes no EXIF at all, so without this
     *  the defected file loses the body, shutter, ISO and focal
     *  length the engine wrote (v1 audit S-09). Orientation is
     *  written as NORMAL on purpose: normalizeOrientation already
     *  rotated the pixels to display orientation, so carrying the
     *  source's 6 or 8 across would rotate the print a second time
     *  (same reason as JpegExif's "orientation is written as 1").
     *  A copy failure is non-fatal: the pixels are fine, only the
     *  metadata is missing, so it logs and the file still ships. */
    private static void copyExif(File source, File dest) {
        try {
            final ExifInterface src =
                    new ExifInterface(source.getAbsolutePath());
            final ExifInterface dst =
                    new ExifInterface(dest.getAbsolutePath());
            for (String tag : EXIF_TAGS_TO_COPY) {
                final String value = src.getAttribute(tag);
                if (value != null) dst.setAttribute(tag, value);
            }
            dst.setAttribute(ExifInterface.TAG_ORIENTATION,
                    String.valueOf(ExifInterface.ORIENTATION_NORMAL));
            dst.saveAttributes();
        } catch (Throwable t) {
            Log.w(TAG, "defect overlay: EXIF copy failed, pixels unaffected: "
                    + t.getMessage());
        }
    }

    /** The roll part of a frame seed ("rollId_frameIndex" -> "rollId").
     *  The leak's geometry is fixed per roll, so it is derived from
     *  this; a seed with no underscore (solo shots) is its own roll. */
    private static String rollKey(String seed) {
        if (seed == null) return "";
        final int cut = seed.lastIndexOf('_');
        return cut < 0 ? seed : seed.substring(0, cut);
    }

    /** Mix a seed string into a 64-bit Random seed. String.hashCode is
     *  specified deterministic, but 32 bits is thin for a Random seed;
     *  this folds every char in and runs a splitmix64 finalizer. */
    static long seedLong(String seed) {
        long h = 0x9E3779B97F4A7C15L;
        if (seed != null) {
            for (int i = 0; i < seed.length(); i++) {
                h = (h ^ seed.charAt(i)) * 0x100000001B3L;
            }
        }
        // splitmix64 finalizer.
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        return h ^ (h >>> 31);
    }

    /** The EXIF orientation of a finished JPEG (1 when absent). The
     *  engine's export carries no rotation guarantee, so normalize the
     *  pixels to display orientation before drawing: a leak belongs at
     *  the displayed top edge, not the stored one. */
    private static int readExifOrientation(File jpeg) {
        try {
            final ExifInterface exif = new ExifInterface(jpeg.getAbsolutePath());
            return exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL);
        } catch (Throwable ignored) {
            return ExifInterface.ORIENTATION_NORMAL;
        }
    }

    /** Rotate/flip the decoded bitmap into display orientation. Returns
     *  the bitmap to draw on (the input when no rotation is needed, a
     *  fresh bitmap otherwise -- the input is recycled then). Null only
     *  when the rotation itself fails. */
    private static Bitmap normalizeOrientation(File jpeg, Bitmap bitmap) {
        final int orientation = readExifOrientation(jpeg);
        final Matrix m = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                m.postScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_ROTATE_180:
                m.postRotate(180f);
                break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                m.postScale(1f, -1f);
                break;
            case ExifInterface.ORIENTATION_TRANSPOSE:
                m.postRotate(90f);
                m.postScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_ROTATE_90:
                m.postRotate(90f);
                break;
            case ExifInterface.ORIENTATION_TRANSVERSE:
                m.postRotate(270f);
                m.postScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_ROTATE_270:
                m.postRotate(270f);
                break;
            default:
                return bitmap; // normal or unknown: nothing to do
        }
        try {
            final Bitmap rotated = Bitmap.createBitmap(bitmap, 0, 0,
                    bitmap.getWidth(), bitmap.getHeight(), m, true);
            if (rotated == null) {
                // The caller reassigns its local to the return value, so
                // a null here would strand the input: recycle it here,
                // like the success path below does.
                bitmap.recycle();
                return null;
            }
            if (rotated != bitmap) bitmap.recycle();
            return rotated;
        } catch (Throwable t) {
            Log.w(TAG, "orientation normalize failed: " + t.getMessage());
            bitmap.recycle();
            return null;
        }
    }

    /** Draw all enabled defects on a mutable bitmap, deterministically
     *  from one Random. Draw order is fixed (leak, scratches, dust),
     *  so the same seed, settings and dimensions always produce the
     *  same layout. The leak also takes the seed string: its geometry
     *  is fixed per roll (see drawLightLeak). */
    static void drawDefects(Bitmap bitmap, Settings settings, long seed,
                            String seedText, int frameIndex, int frameCount) {
        final int w = bitmap.getWidth();
        final int h = bitmap.getHeight();
        if (w <= 0 || h <= 0) return;
        final Random rng = new Random(seed);
        final Canvas canvas = new Canvas(bitmap);
        if (settings.lightLeak) drawLightLeak(canvas, rng, seedText, w, h,
                settings.intensity, frameIndex, frameCount);
        if (settings.scratches) drawScratches(canvas, rng, w, h,
                settings.intensity);
        if (settings.dust) drawDust(canvas, rng, w, h, settings.intensity);
    }

    /** Light leak, done the way a real one behaves.
     *
     * <p>Geometry is fixed per roll -- the same gap gives the same
     * position on frame after frame, so the seed's roll part picks one
     * of two shapes (an edge band or a corner wedge), one of four
     * edges/corners, and one of two colour families (orange-red or
     * magenta). Only the strength varies per frame, from the frame
     * seed. Head frames (index 0-1, loading the roll) and tail frames
     * (last 1-2, winding it back) leak harder, as a real roll does.
     *
     * <p>The leak itself is a gradient from the edge: near-white hot
     * core, orange, then a magenta or deep-red fringe, fading to
     * transparent by mid-frame, composited with SCREEN so it only adds
     * light. It covers about half the frame at most; the far side is
     * untouched. A hot core (ADD) and one thin bright streak keep the
     * edge irregular instead of a clean synthetic gradient. A uniform
     * orange wash over the whole frame is the tell-tale fake; this
     * never does that. */
    private static void drawLightLeak(Canvas canvas, Random rng, String seed,
                                      int w, int h, float intensity,
                                      int frameIndex, int frameCount) {
        final boolean head = frameIndex >= 0 && frameIndex <= 1;
        final boolean tail = frameCount > 0 && frameIndex >= frameCount - 2;
        final boolean edgeFrame = head || tail;
        final float chance = edgeFrame ? 0.90f : 0.50f;
        if (rng.nextFloat() > chance) return;
        final float strength = edgeFrame
                ? (0.55f + 0.45f * rng.nextFloat()) * intensity
                : (0.35f + 0.45f * rng.nextFloat()) * intensity;
        if (strength <= 0f) return;

        // Fixed per roll: shape, side/corner, colour family.
        final long rollHash = seedLong(rollKey(seed));
        final boolean wedge = (rollHash & 1L) == 1L;
        final int side = (int) ((rollHash >>> 1) & 3L);
        final boolean magenta = ((rollHash >>> 3) & 1L) == 1L;
        final int fringe = magenta ? LEAK_MAGENTA : LEAK_DEEP_RED;

        final int alpha = Math.round(LEAK_ALPHA_MIN
                + (LEAK_ALPHA_MAX - LEAK_ALPHA_MIN) * strength);
        final Paint screen = new Paint(Paint.ANTI_ALIAS_FLAG);
        screen.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SCREEN));
        screen.setAlpha(alpha);
        final int shortSide = Math.min(w, h);
        final int longSide = Math.max(w, h);
        final int[] colors = {LEAK_HOT, LEAK_ORANGE, fringe, 0x00000000};
        final float[] stops = {0f, 0.28f, 0.62f, 1f};

        if (!wedge) {
            // Edge band (side 0 top, 1 bottom, 2 left, 3 right): a
            // gradient from the chosen edge, hot at the edge, reddening
            // outward, gone by mid-frame.
            final float depth = (0.40f + 0.20f * rng.nextFloat()) * shortSide;
            switch (side) {
                case 0: // top
                    screen.setShader(new LinearGradient(0, 0, 0, depth,
                            colors, stops, Shader.TileMode.CLAMP));
                    canvas.drawRect(0, 0, w, depth, screen);
                    break;
                case 1: // bottom
                    screen.setShader(new LinearGradient(0, h, 0, h - depth,
                            colors, stops, Shader.TileMode.CLAMP));
                    canvas.drawRect(0, h - depth, w, h, screen);
                    break;
                case 2: // left
                    screen.setShader(new LinearGradient(0, 0, depth, 0,
                            colors, stops, Shader.TileMode.CLAMP));
                    canvas.drawRect(0, 0, depth, h, screen);
                    break;
                default: // right
                    screen.setShader(new LinearGradient(w, 0, w - depth, 0,
                            colors, stops, Shader.TileMode.CLAMP));
                    canvas.drawRect(w - depth, 0, w, h, screen);
                    break;
            }
            // Hot core: a bright spot on the same edge, ADD for the burn.
            final Paint add = new Paint(Paint.ANTI_ALIAS_FLAG);
            add.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.ADD));
            add.setAlpha(Math.min(255, alpha + 30));
            final float coreR = 0.28f * longSide * (0.8f + 0.4f * rng.nextFloat());
            final float hx;
            final float hy;
            switch (side) {
                case 0: hx = w * (0.25f + 0.5f * rng.nextFloat()); hy = 0f; break;
                case 1: hx = w * (0.25f + 0.5f * rng.nextFloat()); hy = h; break;
                case 2: hx = 0f; hy = h * (0.25f + 0.5f * rng.nextFloat()); break;
                default: hx = w; hy = h * (0.25f + 0.5f * rng.nextFloat()); break;
            }
            add.setShader(new RadialGradient(hx, hy, coreR,
                    new int[]{LEAK_HOT, LEAK_ORANGE, 0x00000000},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawCircle(hx, hy, coreR, add);
            // One thin bright streak running in from the same edge.
            final Paint streak = new Paint(Paint.ANTI_ALIAS_FLAG);
            streak.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SCREEN));
            streak.setAlpha(Math.min(255, alpha + 30));
            final float sw = (0.02f + 0.02f * rng.nextFloat()) * longSide;
            final float sLen = depth * (0.6f + 0.3f * rng.nextFloat());
            final float sPos = 0.2f + 0.6f * rng.nextFloat();
            final int[] streakColors = {LEAK_HOT, LEAK_ORANGE, 0x00000000};
            final float[] streakStops = {0f, 0.5f, 1f};
            switch (side) {
                case 0: {
                    final float x = sPos * w;
                    streak.setShader(new LinearGradient(x, 0, x, sLen,
                            streakColors, streakStops, Shader.TileMode.CLAMP));
                    canvas.drawRect(x, 0, x + sw, sLen, streak);
                    break;
                }
                case 1: {
                    final float x = sPos * w;
                    streak.setShader(new LinearGradient(x, h, x, h - sLen,
                            streakColors, streakStops, Shader.TileMode.CLAMP));
                    canvas.drawRect(x, h - sLen, x + sw, h, streak);
                    break;
                }
                case 2: {
                    final float y = sPos * h;
                    streak.setShader(new LinearGradient(0, y, sLen, y,
                            streakColors, streakStops, Shader.TileMode.CLAMP));
                    canvas.drawRect(0, y, sLen, y + sw, streak);
                    break;
                }
                default: {
                    final float y = sPos * h;
                    streak.setShader(new LinearGradient(w, y, w - sLen, y,
                            streakColors, streakStops, Shader.TileMode.CLAMP));
                    canvas.drawRect(w - sLen, y, w, y + sw, streak);
                    break;
                }
            }
            return;
        }

        // Corner wedge (side 0 top-left, 1 top-right, 2 bottom-left,
        // 3 bottom-right): a fan out of the corner, clipped to a
        // triangle, with a diagonal gradient from the corner.
        final float cx = (side == 1 || side == 3) ? w : 0f;
        final float cy = (side >= 2) ? h : 0f;
        final float ex = (0.45f + 0.20f * rng.nextFloat()) * w;
        final float ey = (0.45f + 0.20f * rng.nextFloat()) * h;
        final float px1 = (side == 1 || side == 3) ? w - ex : ex;
        final float py1 = cy;
        final float px2 = cx;
        final float py2 = (side >= 2) ? h - ey : ey;
        final float fx = (px1 + px2) / 2f;
        final float fy = (py1 + py2) / 2f;
        final Path wedgePath = new Path();
        wedgePath.moveTo(cx, cy);
        wedgePath.lineTo(px1, py1);
        wedgePath.lineTo(px2, py2);
        wedgePath.close();
        canvas.save();
        canvas.clipPath(wedgePath);
        screen.setShader(new LinearGradient(cx, cy, fx, fy,
                colors, stops, Shader.TileMode.CLAMP));
        // The rect must cover the whole triangle, not just the corner
        // to the far midpoint: the far edge's endpoints stick out past
        // the midpoint on both axes.
        final float minX = Math.min(cx, Math.min(px1, px2)) - 1;
        final float minY = Math.min(cy, Math.min(py1, py2)) - 1;
        final float maxX = Math.max(cx, Math.max(px1, px2)) + 1;
        final float maxY = Math.max(cy, Math.max(py1, py2)) + 1;
        canvas.drawRect(minX, minY, maxX, maxY, screen);
        canvas.restore();
        final Paint core = new Paint(Paint.ANTI_ALIAS_FLAG);
        core.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.ADD));
        core.setAlpha(Math.min(255, alpha + 30));
        final float coreR = 0.30f * longSide * (0.8f + 0.4f * rng.nextFloat());
        core.setShader(new RadialGradient(cx, cy, coreR,
                new int[]{LEAK_HOT, LEAK_ORANGE, 0x00000000},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, coreR, core);
    }


    /** Film-transport scratches: thin, straight, vertical, faint.
     *  Count and alpha scale with intensity; width never exceeds 2 px. */
    private static void drawScratches(Canvas canvas, Random rng, int w, int h,
                                      float intensity) {
        final int count = 3 + Math.round(5 * intensity);
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (int i = 0; i < count; i++) {
            final float x = rng.nextFloat() * w;
            final float y0 = rng.nextFloat() * h * 0.3f;
            final float y1 = Math.min(h, y0 + h * (0.4f + 0.6f * rng.nextFloat()));
            final int alpha = SCRATCH_ALPHA_MIN
                    + Math.round(rng.nextFloat() * SCRATCH_ALPHA_RANGE);
            final int color = rng.nextFloat() < 0.6f
                    ? (alpha << 24) | 0x00FFFFFF
                    : (alpha << 24) | 0x00111111;
            paint.setColor(color);
            paint.setStrokeWidth(rng.nextFloat() < 0.75f ? 1f : 2f);
            canvas.drawLine(x, y0, x, y1, paint);
        }
    }

    /** Darkroom dust: tiny low-alpha specks, dark or bright, scattered
     *  over the frame. Count scales with intensity. */
    private static void drawDust(Canvas canvas, Random rng, int w, int h,
                                 float intensity) {
        final int count = 20 + Math.round(60 * intensity);
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (int i = 0; i < count; i++) {
            final float x = rng.nextFloat() * w;
            final float y = rng.nextFloat() * h;
            final float r = 1f + rng.nextFloat() * 2f;
            final int alpha = DUST_ALPHA_MIN
                    + Math.round(rng.nextFloat() * DUST_ALPHA_RANGE);
            final int color = rng.nextFloat() < 0.5f
                    ? (alpha << 24) | 0x00FFFFFF
                    : (alpha << 24) | 0x00111111;
            paint.setColor(color);
            canvas.drawCircle(x, y, r, paint);
        }
    }
}
