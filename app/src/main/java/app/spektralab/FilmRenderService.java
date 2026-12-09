package app.spektralab;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import app.spektralab.engine.FotuFilm;
import app.spektralab.engine.SpektraLabEngine;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/**
 * Phase 1: the one place that turns a captured original into a finished picture.
 *
 * <p>Contract: give it a captured file (DNG from the camera, or a JPEG when the
 * camera has no RAW_SENSOR) plus a film and a paper; it opens the original
 * through the existing engine entries, exports one full-size JPEG and saves it
 * to the album (Pictures/SpektraLab, Downloads/SpektraLab as fallback), and
 * returns the album Uri. It is synchronous: call it from a background thread.
 *
 * <p>Serial by construction (AGENT_RULES §2.1): at most one render is in flight
 * in the whole process. A second call while one is running fails loudly with
 * IllegalStateException instead of queueing behind it -- Phase 1 has exactly
 * one caller (CameraActivity, one shot at a time), so there is nothing to
 * queue, and a silent wait would look like a hung shutter. The cap is 1 in
 * flight, 0 queued.
 *
 * <p>Release (AGENT_RULES §2.2): the session is closed and the engine pool is
 * trimmed in a finally block on every path, success or failure; the JPEG
 * staging buffer is freed as soon as the engine has its own copy. A failure
 * throws IOException with the engine's own message -- never a silent drop.
 *
 * <p>Scope: Phase 1 covers the SpektraLab engine only. A stock id carrying the
 * {@code fotu:} prefix is rejected loudly instead of being sent to the wrong
 * engine (which would die with "bad stock name", see MainActivity.loadRawImage).
 * The Fotufilm branch needs MainActivity's frame-format, grain and view state
 * to build its slots string (MainActivity.fotuSlots), and there is no film
 * picker in this phase to own that state; it arrives with the picker.
 *
 * <p>The engine is shared with MainActivity, not created here: a second
 * Vulkan device would upload every LUT a second time and hold a second full
 * working set on an 8 GB phone. MainActivity binds its engine (already
 * created by ensureEngine, with its env vars and device probe) before it
 * launches the camera page; this service only ever uses the bound one.
 */
public final class FilmRenderService {

    /** Default film and paper for a capture: both profiles exist in the engine
     *  resources at 445e314 (engine/resources/profiles/kodak_portra_400.json,
     *  kodak_portra_endura.json). */
    public static final String DEFAULT_FILM = "kodak_portra_400";
    public static final String DEFAULT_PAPER = "kodak_portra_endura";

    /** MainActivity.SPK_JPEG_Q (L31609). */
    private static final int JPEG_QUALITY = 95;
    /** MainActivity.exportImage's exportJpeg / exportUltraHdr calls. */
    private static final int EXPORT_STRIP_ROWS = 512;
    /** MainActivity.IMPORT_LONG_EDGE (L35828). */
    private static final int IMPORT_LONG_EDGE = 12000;
    /** The preview_long_edge in MainActivity.loadRawImage's open paramsJson. */
    private static final int PREVIEW_LONG_EDGE = 2048;
    /** MainActivity.printExposure default (L344). */
    private static final float PRINT_EXPOSURE = 1.00f;
    /** The tier a finished file is exported at (EXPORT_SIZES). */
    private static final String EXPORT_TIER = "full";

    // ------------------------------------------------------------------ binding

    private static volatile SpektraLabEngine sharedEngine;
    private static volatile int sharedMaxPixels;
    private static volatile int sharedMaxLongEdge = IMPORT_LONG_EDGE;

    /**
     * Hand the service the engine MainActivity already created, plus the
     * device's import caps (MainActivity.maxImportPixels() and
     * IMPORT_LONG_EDGE). Called by MainActivity before it launches the
     * camera page. The binding lives as long as MainActivity does; a process
     * death clears it, and the camera page then reports "engine not ready"
     * instead of rendering against a dead handle.
     */
    public static void bind(SpektraLabEngine engine, int maxPixels, int maxLongEdge) {
        if (engine == null) throw new IllegalArgumentException("engine is null");
        if (maxLongEdge <= 0) throw new IllegalArgumentException("maxLongEdge must be positive");
        sharedEngine = engine;
        sharedMaxPixels = Math.max(0, maxPixels);
        sharedMaxLongEdge = maxLongEdge;
    }

    public static boolean isBound() {
        return sharedEngine != null;
    }

    // ------------------------------------------------------------------ serial gate

    private static final Object RENDER_GATE = new Object();
    private static boolean rendering = false;

    private FilmRenderService() {
    }

    /**
     * Renders one captured original and saves the finished JPEG to the album.
     *
     * @param context    for the cache dir and the MediaStore write
     * @param sourcePath the captured file: a .dng (RAW path) or a .jpg/.jpeg
     *                   (bitmap path). Anything else is rejected loudly.
     * @param filmStock  engine-1 film id, or null for the Phase 1 default. A
     *                   {@code fotu:} id is rejected (see the class note).
     * @param printStock paper id, or null for the Phase 1 default
     * @return the album Uri of the finished picture
     * @throws IOException on any failure: missing file, engine refusal,
     *                     export failure, or album write failure
     */
    public static Uri render(Context context, String sourcePath,
                             String filmStock, String printStock) throws IOException {
        if (context == null) throw new IllegalArgumentException("context is null");
        if (sourcePath == null || sourcePath.isEmpty()) {
            throw new IllegalArgumentException("sourcePath is empty");
        }
        final File source = new File(sourcePath);
        if (!source.isFile()) throw new IOException("原图不见了：" + sourcePath);
        if (filmStock != null && FotuFilm.isFotu(filmStock)) {
            throw new IllegalArgumentException("Phase 1 只支持 SpektraLab 引擎胶片，不支持 fotufilm（"
                    + filmStock + "）。fotufilm 需要主界面的片幅/颗粒/视图状态，随选片器在 Phase 2 接入。");
        }
        final String film = (filmStock == null || filmStock.isEmpty()) ? DEFAULT_FILM : filmStock;
        final String paper = (printStock == null || printStock.isEmpty()) ? DEFAULT_PAPER : printStock;
        final SpektraLabEngine engine = sharedEngine;
        if (engine == null) {
            throw new IllegalStateException("渲染引擎未就绪：请从主界面重新进入相机。");
        }
        synchronized (RENDER_GATE) {
            if (rendering) throw new IllegalStateException("已有渲染在进行，请等它完成。");
            rendering = true;
        }
        try {
            return renderLocked(context, engine, source, film, paper);
        } finally {
            synchronized (RENDER_GATE) {
                rendering = false;
            }
        }
    }

    private static Uri renderLocked(Context context, SpektraLabEngine engine,
                                    File source, String film, String paper) throws IOException {
        final String lowerName = source.getName().toLowerCase(Locale.US);
        final boolean raw = lowerName.endsWith(".dng");
        final boolean jpeg = lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg");
        if (!raw && !jpeg) {
            throw new IOException("不支持的原图格式：" + source.getName()
                    + "（Phase 1 只接受 DNG 或 JPEG）");
        }
        final String params = buildParams(film, paper);
        final File tmp = new File(context.getCacheDir(),
                "phase1-" + System.currentTimeMillis() + ".jpg");
        SpektraLabEngine.Session session = null;
        try {
            if (raw) {
                // A different frame is a different decode: drop the LibRaw
                // cache before opening, exactly as MainActivity.loadRawImage does.
                try {
                    SpektraLabEngine.clearRawCache();
                } catch (Throwable ignored) {
                }
                session = engine.openRawSession(source.getAbsolutePath(), params,
                        sharedMaxPixels, sharedMaxLongEdge);
            } else {
                session = openBitmapSession(engine, source);
            }
            // A bitmap session gets no params at open (openSession takes no
            // paramsJson); a RAW session already applied them at open.
            // One call covers both: re-applying identical values to a RAW
            // session is a no-op. Without this a JPEG capture would develop
            // with the engine's defaults instead of the chosen film/paper.
            session.setParams(params);
            final int[] info = session.exportJpeg(tmp.getAbsolutePath(),
                    JPEG_QUALITY, EXPORT_STRIP_ROWS, EXPORT_TIER);
            if (info == null || info.length < 2 || info[0] <= 0 || info[1] <= 0) {
                throw new IOException("渲染引擎没有返回成片尺寸。");
            }
            return saveToAlbum(context, tmp,
                    "SpektraLab_" + System.currentTimeMillis() + ".jpg");
        } catch (RuntimeException e) {
            throw new IOException("渲染失败：" + String.valueOf(e.getMessage()), e);
        } finally {
            if (session != null) {
                try {
                    session.close();
                } catch (Throwable ignored) {
                }
            }
            // The export's pool goes back before anything else runs
            // (MainActivity.exportImage's finally block).
            try {
                engine.trimPool();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * The open paramsJson, built exactly as MainActivity.loadRawImage builds
     * it: the film key is omitted when there is no film (the engine keeps its
     * own default), and Locale.US so a comma-decimal locale cannot corrupt
     * the JSON (SL-261121-130E).
     */
    private static String buildParams(String film, String paper) {
        final String filmField = (film == null || film.isEmpty()) ? ""
                : String.format(Locale.US, "\"film_stock\":\"%s\",", film);
        return String.format(Locale.US,
                "{%s\"print_stock\":\"%s\",\"input_color_space\":\"ProPhoto RGB\","
                        + "\"input_cctf_decoding\":false,\"output_color_space\":\"sRGB\","
                        + "\"print_exposure\":%.2f,\"preview_long_edge\":%d}",
                filmField, paper, PRINT_EXPOSURE, PREVIEW_LONG_EDGE);
    }

    /**
     * The JPEG fallback: decode to ARGB, lift the rows into a native float
     * buffer and open a bitmap session -- the same three steps as
     * MainActivity.loadImage (allocPixels / liftRows / openSession). The
     * staging buffer is freed as soon as the engine has its own copy.
     * A frame past the device's import cap is decoded down to it
     * (inSampleSize, power of two), the same "缩到建议尺寸" MainActivity
     * offers on import.
     */
    private static SpektraLabEngine.Session openBitmapSession(SpektraLabEngine engine,
                                                              File source) throws IOException {
        final BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(source.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw new IOException("JPEG 解码失败：" + source.getName());
        }
        final BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        final long area = (long) bounds.outWidth * bounds.outHeight;
        if (sharedMaxPixels > 0 && area > sharedMaxPixels) {
            int sample = 1;
            while (area / ((long) sample * sample) > sharedMaxPixels) sample *= 2;
            opts.inSampleSize = sample;
        }
        final Bitmap bitmap = BitmapFactory.decodeFile(source.getAbsolutePath(), opts);
        if (bitmap == null) throw new IOException("JPEG 解码失败：" + source.getName());
        final int w = bitmap.getWidth();
        final int h = bitmap.getHeight();
        if (w <= 0 || h <= 0) {
            bitmap.recycle();
            throw new IOException("JPEG 尺寸无效：" + source.getName());
        }
        final long pixelBytes = (long) w * h * 12L;
        long staging = 0;
        try {
            staging = SpektraLabEngine.allocPixels(pixelBytes);
            liftRows(bitmap, staging, w, h);
            final SpektraLabEngine.Session session =
                    engine.openSession(staging, w, h, 3, pixelBytes);
            SpektraLabEngine.freePixels(staging);
            staging = 0;
            return session;
        } catch (RuntimeException e) {
            throw new IOException("打开 JPEG 会话失败：" + String.valueOf(e.getMessage()), e);
        } finally {
            bitmap.recycle();
            if (staging != 0) {
                try {
                    SpektraLabEngine.freePixels(staging);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** MainActivity.liftRows, verbatim: a band a call, not a row a call. */
    private static void liftRows(Bitmap from, long dst, int w, int h) {
        if (from == null || dst == 0 || w <= 0 || h <= 0) return;
        final int band = Math.max(1, Math.min(h, 64));
        final int[] scratch = new int[w * band];
        for (int y = 0; y < h; y += band) {
            final int n = Math.min(band, h - y);
            from.getPixels(scratch, 0, w, 0, y, w, n);
            SpektraLabEngine.fillRow(dst, (long) y * w, scratch, w * n);
        }
    }

    /**
     * The album write, following MainActivity.writeExportFile: Pictures /
     * SpektraLab first (two attempts, the second with a timestamped name),
     * Downloads / SpektraLab on SDK 29+ when the album refuses it. The
     * export log (recordExport) is MainActivity's own bookkeeping and is not
     * replicated here: the file is in the album either way.
     */
    private static Uri saveToAlbum(Context context, File tmp,
                                   String displayName) throws IOException {
        if (tmp == null || !tmp.isFile()) {
            throw new IOException("要写入的文件不见了："
                    + (tmp == null ? "null" : tmp.getName()));
        }
        final ContentResolver resolver = context.getContentResolver();
        Throwable lastError = null;
        for (int attempt = 0; attempt < 2; ++attempt) {
            final String name = attempt == 0 ? displayName
                    : "SpektraLab_" + System.currentTimeMillis() + "_r.jpg";
            final ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            v.put(MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/SpektraLab");
            v.put(MediaStore.Images.Media.IS_PENDING, 1);
            Uri uri = null;
            try {
                uri = resolver.insert(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            } catch (Throwable t) {
                lastError = t;
            }
            if (uri == null) continue;
            try {
                copyFileInto(resolver, tmp, uri);
                v.clear();
                v.put(MediaStore.Images.Media.IS_PENDING, 0);
                resolver.update(uri, v, null, null);
                return uri;
            } catch (Throwable t) {
                lastError = t;
                try {
                    resolver.delete(uri, null, null);
                } catch (Throwable ignored) {
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            Uri uri = null;
            try {
                final ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME,
                        "SpektraLab_" + System.currentTimeMillis() + ".jpg");
                v.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + "/SpektraLab");
                v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri != null) {
                    copyFileInto(resolver, tmp, uri);
                    v.clear();
                    v.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    resolver.update(uri, v, null, null);
                    return uri;
                }
            } catch (Throwable t) {
                lastError = t;
                if (uri != null) {
                    try {
                        resolver.delete(uri, null, null);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        throw new IOException("相册写入失败（" + lastError + "）。照片已经渲染好，"
                + "是系统相册没有接受这个文件。");
    }

    private static void copyFileInto(ContentResolver resolver, File tmp,
                                     Uri uri) throws IOException {
        try (InputStream in = new FileInputStream(tmp);
             OutputStream out = resolver.openOutputStream(uri)) {
            if (out == null) throw new IOException("相册拒绝写入：" + uri);
            final byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (n == 0) continue;
                out.write(buf, 0, n);
            }
        }
    }
}
