package app.spektralab;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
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
 * <p>Restraint is the point: leak alpha tops out near 27%, scratches
 * are 1-2 px at alpha 28-60, dust is 1-3 px at alpha 30-70. Nothing
 * here is allowed to hide the subject -- but the caps are set where
 * the effects are actually visible on a phone screen (the first
 * calibration sat below the visible threshold and the feature
 * looked dead). Head frames (index 0-1, loading
 * the roll) and tail frames (last 1-2, winding it back) leak more
 * often and harder, as a real roll does; middle frames mostly get a
 * faint edge leak, if anything.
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

    /** Leak palette: warm red / amber / magenta, as real light fog. */
    private static final int[] LEAK_COLORS = {
            0xFFFFB347, 0xFFFF6B4A, 0xFFFF4DD2, 0xFFE63B3B,
    };

    /** Leak alpha cap (0-255): even a full-strength head-frame leak
     *  never exceeds ~27% opacity. Calibrated 2026-12-10: the first
     *  cap (46, ~18%) was below the visible threshold on a phone
     *  screen -- the feature looked dead. Still restrained, now
     *  actually visible. */
    private static final int LEAK_ALPHA_MAX = 70;
    /** Edge-band alpha cap, lower than the main bloom. */
    private static final int LEAK_BAND_ALPHA_MAX = 48;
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
            drawDefects(bitmap, settings, seedLong(seed), frameIndex, frameCount);
            reencoded = new File(jpeg.getParentFile(),
                    "defects-" + System.currentTimeMillis() + ".jpg");
            try (FileOutputStream out = new FileOutputStream(reencoded)) {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG,
                        JPEG_QUALITY, out)) {
                    Log.w(TAG, "defect overlay: re-encode failed, shipping clean");
                    return false;
                }
            }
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
            if (rotated == null) return null;
            if (rotated != bitmap) bitmap.recycle();
            return rotated;
        } catch (Throwable t) {
            Log.w(TAG, "orientation normalize failed: " + t.getMessage());
            return null;
        }
    }

    /** Draw all enabled defects on a mutable bitmap, deterministically
     *  from one Random. Draw order is fixed (leak, scratches, dust),
     *  so the same seed, settings and dimensions always produce the
     *  same layout. */
    static void drawDefects(Bitmap bitmap, Settings settings, long seed,
                            int frameIndex, int frameCount) {
        final int w = bitmap.getWidth();
        final int h = bitmap.getHeight();
        if (w <= 0 || h <= 0) return;
        final Random rng = new Random(seed);
        final Canvas canvas = new Canvas(bitmap);
        if (settings.lightLeak) drawLightLeak(canvas, rng, w, h,
                settings.intensity, frameIndex, frameCount);
        if (settings.scratches) drawScratches(canvas, rng, w, h,
                settings.intensity);
        if (settings.dust) drawDust(canvas, rng, w, h, settings.intensity);
    }

    /** Head frames (index 0-1, loading the roll) and tail frames (last
     *  1-2, winding it back) leak more often and harder; middle frames
     *  mostly get a faint edge leak, if anything. */
    private static void drawLightLeak(Canvas canvas, Random rng, int w, int h,
                                      float intensity, int frameIndex,
                                      int frameCount) {
        final boolean head = frameIndex >= 0 && frameIndex <= 1;
        final boolean tail = frameCount > 0 && frameIndex >= frameCount - 2;
        final boolean edge = head || tail;
        // Chances raised 2026-12-10 (was 0.70 / 0.15): a user testing
        // the feature mostly draws middle frames, and 15% meant "looks
        // dead". Randomness stays, but a switched-on leak now shows up.
        final float chance = edge ? 0.85f : 0.30f;
        if (rng.nextFloat() > chance) return;
        final float strength = edge
                ? (0.45f + 0.55f * rng.nextFloat()) * intensity
                : (0.25f + 0.45f * rng.nextFloat()) * intensity;
        if (strength <= 0f) return;
        final int layers = 2 + rng.nextInt(2);
        final int longEdge = Math.max(w, h);
        // One edge is the leak's source; every layer blooms from it.
        final int side = rng.nextInt(4); // 0 left, 1 top, 2 right, 3 bottom
        for (int i = 0; i < layers; i++) {
            final int color = LEAK_COLORS[rng.nextInt(LEAK_COLORS.length)];
            final float cx;
            final float cy;
            switch (side) {
                case 0: cx = -0.10f * w + rng.nextFloat() * 0.20f * w; cy = rng.nextFloat() * h; break;
                case 1: cx = rng.nextFloat() * w; cy = -0.10f * h + rng.nextFloat() * 0.20f * h; break;
                case 2: cx = 1.10f * w - rng.nextFloat() * 0.20f * w; cy = rng.nextFloat() * h; break;
                default: cx = rng.nextFloat() * w; cy = 1.10f * h - rng.nextFloat() * 0.20f * h; break;
            }
            final float radius = (0.5f + 0.6f * rng.nextFloat()) * longEdge;
            final int alpha = Math.max(1,
                    Math.round(strength * LEAK_ALPHA_MAX * (0.6f + 0.4f * rng.nextFloat())));
            final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setShader(new RadialGradient(cx, cy, radius,
                    new int[]{(alpha << 24) | (color & 0x00FFFFFF), 0x00000000},
                    new float[]{0f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, paint);
        }
        // A thin fog band hugging the same edge, for the "edge leak" read.
        final int bandAlpha = Math.max(1, Math.round(strength * LEAK_BAND_ALPHA_MAX));
        final int bandColor = LEAK_COLORS[rng.nextInt(LEAK_COLORS.length)];
        final Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float bandDepth = 0.12f * Math.min(w, h);
        switch (side) {
            case 0:
                band.setShader(new LinearGradient(0, 0, bandDepth, 0,
                        (bandAlpha << 24) | (bandColor & 0x00FFFFFF), 0x00000000,
                        Shader.TileMode.CLAMP));
                canvas.drawRect(0, 0, bandDepth, h, band);
                break;
            case 1:
                band.setShader(new LinearGradient(0, 0, 0, bandDepth,
                        (bandAlpha << 24) | (bandColor & 0x00FFFFFF), 0x00000000,
                        Shader.TileMode.CLAMP));
                canvas.drawRect(0, 0, w, bandDepth, band);
                break;
            case 2:
                band.setShader(new LinearGradient(w, 0, w - bandDepth, 0,
                        (bandAlpha << 24) | (bandColor & 0x00FFFFFF), 0x00000000,
                        Shader.TileMode.CLAMP));
                canvas.drawRect(w - bandDepth, 0, w, h, band);
                break;
            default:
                band.setShader(new LinearGradient(0, h, 0, h - bandDepth,
                        (bandAlpha << 24) | (bandColor & 0x00FFFFFF), 0x00000000,
                        Shader.TileMode.CLAMP));
                canvas.drawRect(0, h - bandDepth, w, h, band);
                break;
        }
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
