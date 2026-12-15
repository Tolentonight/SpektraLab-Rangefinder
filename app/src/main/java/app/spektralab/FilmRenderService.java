package app.spektralab;

import android.app.ActivityManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import app.spektralab.engine.FotuFilm;
import app.spektralab.engine.SpektraLabEngine;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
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
 * <p>Scope: the SpektraLab engine is the default path. A stock id carrying
 * the {@code fotu:} prefix takes the Fotufilm branch ({@link #renderFotuLocked}):
 * it needs no SpektraLab session -- FotuFilm.process takes the captured
 * file by path and the stock's cfg skeleton -- and it is given the same
 * treatment the editor gives a frame nobody touched: every adjustment at
 * its default, the stock's default medium, and only the stock's native
 * frame-gauge slot, so the engine's own calibration stands
 * (MainActivity.fotuSlots otherwise rests at identity: fotuFilmGrain
 * defaults false, grain and preflash are 0, the view and curves are the
 * identity). The two engines share one serial gate
 * (RENDER_GATE) and one album write, so a Fotufilm frame and a SpektraLab
 * frame can never render at the same time.
 *
 * <p>The engine is shared with MainActivity, not created here: a second
 * Vulkan device would upload every LUT a second time and hold a second full
 * working set on an 8 GB phone. MainActivity binds its engine (already
 * created by ensureEngine, with its env vars and device probe) before it
 * launches the camera page; this service only ever uses the bound one.
 * The Fotufilm branch needs no bound engine.
 */
public final class FilmRenderService {

    private static final String TAG = "FilmRenderService";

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
    /** MainActivity.FOTU_JPEG_Q (L31703). */
    private static final float FOTU_JPEG_Q = 0.98f;
    /** MainActivity.fotuTableCache's cap: the table cache keeps at most
     *  this many files, oldest deleted first. */
    private static final int FOTU_TABLE_CACHE_MAX = 160;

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

    /** Clear the binding when the bound engine has been closed (see
     *  MainActivity.onDestroy / rebuildEngineAndReload). close() does
     *  not zero the engine handle, so nothing can tell a dead engine
     *  from a live one afterwards -- a stale binding would be adopted
     *  again by ensureEngine/ensureBound and render against freed
     *  native state. Only clears when the given instance is the one
     *  bound. */
    public static void unbindIf(SpektraLabEngine engine) {
        if (engine == null) return;
        synchronized (ENSURE_LOCK) {
            if (sharedEngine == engine) sharedEngine = null;
        }
    }

    /** The engine bound by {@link #bind}, or null when nothing is bound.
     *  MainActivity.ensureEngine() reuses this instead of building a
     *  second Vulkan device when the darkroom has already bound one. */
    public static SpektraLabEngine boundEngine() {
        return sharedEngine;
    }

    /**
     * Claim the process-wide render gate for a render that does not go
     * through {@link #render} (the editor's own canvas renders).
     *
     * <p>Why a flag, not the lock object: {@code RENDER_GATE} is only
     * ever held for the instant the flag is checked -- the render
     * itself runs after it is released -- so synchronizing on the bare
     * object for a whole render would serialize nothing. The flag is
     * the gate: at most one render in the process holds it, and a
     * second render must defer (or fail) instead of interleaving on
     * the one shared native result buffer. The claim is not re-entrant
     * and is released by {@link #releaseRender}; a caller that claims
     * must release on every exit path, including early returns.
     *
     * @return true when the gate was free and is now held by the caller
     */
    public static boolean tryClaimRender() {
        synchronized (RENDER_GATE) {
            if (rendering) return false;
            rendering = true;
            return true;
        }
    }

    /** Release a claim taken by {@link #tryClaimRender} (or by
     *  {@link #render}). Safe to call when nothing is claimed: it
     *  only clears the flag. Callers that release twice for one claim
     *  must guard against clearing a newer claim -- see
     *  MainActivity's ownership flag. */
    public static void releaseRender() {
        synchronized (RENDER_GATE) {
            rendering = false;
        }
    }

    /** True when a render currently holds the gate (see
     *  {@link #tryClaimRender}). The develop service polls this
     *  before its scan so it waits for an editor export to finish
     *  instead of failing its first frame (S-05). */
    public static boolean isRendering() {
        synchronized (RENDER_GATE) {
            return rendering;
        }
    }

    /** How many develop scans are currently running (S-13). The
     *  shared engine must not be closed while a scan is in flight --
     *  the scan renders through the bound engine. Guarded by
     *  ENSURE_LOCK, the same lock that creates and unbinds the
     *  engine, so a close racing a scan start cannot slip between
     *  the check and the close. */
    private static int scanCount = 0;

    /** Mark a develop scan as running. Called by DevelopService
     *  before its scan loop; balanced by {@link #releaseScan} on
     *  every exit. */
    public static void acquireScan() {
        synchronized (ENSURE_LOCK) {
            scanCount++;
        }
    }

    /** Mark a develop scan as finished. */
    public static void releaseScan() {
        synchronized (ENSURE_LOCK) {
            if (scanCount > 0) scanCount--;
        }
    }

    /** True when a develop scan is currently running. */
    public static boolean isScanActive() {
        synchronized (ENSURE_LOCK) {
            return scanCount > 0;
        }
    }

    // ------------------------------------------------------------------ self-healing bind

    /** The one engine-creation lock in this process. Every path that
     *  builds (or adopts) the shared Vulkan device synchronizes on
     *  this lock: {@link #ensureBound}, {@link #unbindIf}, and
     *  MainActivity.ensureEngine(). Two creation paths used to take
     *  two different locks (and the RAW import path took none), so a
     *  cold start could build a second device next to the first --
     *  two full working sets on an 8 GB phone, and the second one
     *  running on the engine's default env. Package-visible on
     *  purpose: MainActivity is in this package and must take the
     *  same lock. */
    static final Object ENSURE_LOCK = new Object();

    /**
     * Make sure the render engine exists and is bound, creating it when
     * this process has none -- no MainActivity needed.
     *
     * <p>Why this exists: the binding is a static field, so it dies with
     * the process. MainActivity normally creates the engine (openCamera,
     * or the film-work warm-up at startup), but two paths run without
     * it: the darkroom can be reached seconds after launch, while the
     * warm-up is still building the Vulkan device; and after a process
     * death Android restores the camera page directly, without ever
     * running MainActivity's warm-up. Both used to fail with
     * "渲染引擎未就绪", telling the user to go back and re-enter.
     *
     * <p>What it does: the same creation MainActivity.ensureEngine()
     * performs, with its defaults (the hidden tester overrides -- the
     * simulated storage limit, band cap, pixel cap -- are MainActivity's
     * and are not read here; a re-created engine runs at the device's
     * own limits). It only ever wraps the engine's public entries
     * (setEnv, create, deviceProfile, maxFramePixels); it does not
     * touch the engine, its profiles, or its JNI.
     *
     * <p>One engine per process, by construction: MainActivity's
     * ensureEngine() binds the engine it creates to this service, so
     * once any engine exists in this process this method sees it and
     * returns without creating a second Vulkan device. The guarantee
     * is the shared ENSURE_LOCK: ensureEngine() creates and adopts
     * under the same lock, so the two paths can never build in
     * parallel. Call only from a worker thread: creating the engine
     * builds the Vulkan device and uploads every LUT, which takes
     * 1-2 s and does disk I/O.
     *
     * @throws Exception when the engine cannot be created (the driver
     *                   refused the Vulkan device, or the resources
     *                   cannot be staged); the caller reports it.
     */
    public static void ensureBound(Context context) throws Exception {
        if (sharedEngine != null) return;
        synchronized (ENSURE_LOCK) {
            if (sharedEngine != null) return;
            SpektraLabEngine.setEnv("SPEKTRAFILM_STORAGE_LIMIT", "0");
            app.spektralab.compat.Compat.applyGraphicsEnv();
            SpektraLabEngine.setEnv("SPK_BAND_ROWS",
                    Integer.toString(app.spektralab.compat.Compat.graphics().bandRows));
            SpektraLabEngine.setEnv("SPK_BAND_CAP", "0");
            SpektraLabEngine.setEnv("SPK_SCRATCH_DIR",
                    context.getCacheDir().getAbsolutePath());
            SpektraLabEngine.setEnv("SPK_MAX_CANVAS_PIXELS", "0");
            final String resourcesDir = stageResources(context);
            final File vkLog = new File(context.getCacheDir(), "vk.log");
            final SpektraLabEngine engine = SpektraLabEngine.create(
                    resourcesDir, vkLog.getAbsolutePath());
            if (engine == null) {
                throw new IOException("渲染引擎创建失败：驱动拒绝了 Vulkan 设备。");
            }
            // The import cap: the same math as
            // MainActivity.maxImportPixels(), without its debug
            // overrides. maxFramePixels() answers 0 on purpose (the
            // renderer bands), so there is no binding-range fallback;
            // the memory cap is the device's own number.
            long byBinding = Long.MAX_VALUE;
            try {
                final int byNative = engine.maxFramePixels();
                if (byNative > 0) byBinding = byNative;
            } catch (Throwable ignored) {
            }
            final long byMemory = DeviceProbe.maxPixelsByMemory(
                    Math.max(availableMemoryBytes(context),
                            (long) (totalMemoryBytes(context) * 0.45)));
            long px = Math.min(byBinding, byMemory);
            px = Math.min(Math.max(px, 1_000_000L), Integer.MAX_VALUE);
            bind(engine, (int) px, IMPORT_LONG_EDGE);
        }
    }

    /** Total physical RAM, from the ActivityManager. */
    private static long totalMemoryBytes(Context context) {
        try {
            final ActivityManager am = (ActivityManager)
                    context.getSystemService(Context.ACTIVITY_SERVICE);
            final ActivityManager.MemoryInfo mi =
                    new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.totalMem;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** Currently free RAM; 0 when it cannot be read. */
    private static long availableMemoryBytes(Context context) {
        try {
            final ActivityManager am = (ActivityManager)
                    context.getSystemService(Context.ACTIVITY_SERVICE);
            final ActivityManager.MemoryInfo mi =
                    new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.availMem;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /**
     * The engine's unpacked `resources` tree. Since 1.7.8fv the assets
     * ship packed (pack-core.lz) and AssetPack owns the unpack into
     * filesDir/pack-core; this service must read the same tree
     * MainActivity.getResourcesDir() hands the engine, never stage a
     * second copy.
     *
     * <p>pack-core deliberately excludes resources/vulkan: the 67
     * SPIR-V modules stay loose assets and are mirrored next to the
     * unpacked tree. MainActivity repaints that mirror in
     * getResourcesDir(), but an engine created here (develop scan
     * after process death, before MainActivity ever ran) needs the
     * shaders too, so this path mirrors them itself, count-checked
     * the same way: a stale or partial mirror is rebuilt, never
     * trusted by marker alone.
     */
    private static String stageResources(Context context) throws IOException {
        final File pack = app.spektralab.engine.AssetPack.ensure(context, "core");
        final File resources = new File(pack, "resources");
        mirrorVulkanShaders(context, resources);
        cleanupOrphanTrees(context);
        return resources.getAbsolutePath();
    }

    /** Copy assets/resources/vulkan/*.spv into the unpacked tree when
     *  the mirror's .spv count differs from the asset count. Staged
     *  then swapped by rename, mirroring MainActivity's repaint, so a
     *  killed copy never leaves a half-written shader set in place. */
    private static void mirrorVulkanShaders(Context context, File resources)
            throws IOException {
        final AssetManager assets = context.getAssets();
        final String[] names = assets.list("resources/vulkan");
        if (names == null || names.length == 0) {
            throw new IOException("assets/resources/vulkan 为空，无法镜像 SPIR-V。");
        }
        int want = 0;
        for (String n : names) if (n.endsWith(".spv")) ++want;
        final File vulkan = new File(resources, "vulkan");
        int have = 0;
        final String[] existing = vulkan.list();
        if (existing != null) {
            for (String n : existing) if (n.endsWith(".spv")) ++have;
        }
        if (have == want) return;
        final File staging = new File(resources, "vulkan.staging");
        final File old = new File(resources, "vulkan.old");
        deleteTreeQuietly(staging);
        deleteTreeQuietly(old);
        if (!staging.mkdirs() && !staging.isDirectory()) {
            throw new IOException("无法创建 SPIR-V 镜像目录。");
        }
        final byte[] buf = new byte[64 * 1024];
        for (String n : names) {
            if (!n.endsWith(".spv")) continue;
            try (InputStream in = assets.open("resources/vulkan/" + n);
                 OutputStream out = new FileOutputStream(new File(staging, n))) {
                int r;
                while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            }
        }
        if (vulkan.exists() && !vulkan.renameTo(old)) deleteTreeQuietly(vulkan);
        if (!staging.renameTo(vulkan)) {
            if (old.exists()) old.renameTo(vulkan);
            throw new IOException("SPIR-V 镜像切换失败。");
        }
        deleteTreeQuietly(old);
    }

    private static void deleteTreeQuietly(File f) {
        if (f == null || !f.exists()) return;
        final File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTreeQuietly(k);
        // Best-effort: a survivor is retried on the next stage.
        f.delete();
    }

    /**
     * One-time cleanup of the pre-1.7.8fv unpack trees. The 1.7.4t fork
     * staged filesDir/resources (marker `.bundle`) and filesDir/fotufilm
     * (marker `.unpacked-<versionCode>-e`); 1.7.8fv reads
     * filesDir/pack-core and filesDir/pack-fotu instead, so the old
     * trees (~80 MB) are orphans after the upgrade. Only a directory
     * carrying the old marker is deleted, and only once the pack tree
     * exists, so a failed unpack never costs the fallback copy.
     * Best-effort: a delete that fails just leaves the orphan for the
     * next launch to retry.
     */
    private static volatile boolean orphanCleanupDone = false;

    private static void cleanupOrphanTrees(Context context) {
        if (orphanCleanupDone) return;
        orphanCleanupDone = true;
        try {
            final File files = context.getFilesDir();
            final File oldResources = new File(files, "resources");
            if (new File(oldResources, ".bundle").isFile()) {
                deleteTree(oldResources);
            }
            final File oldFotu = new File(files, "fotufilm");
            final String[] kids = oldFotu.list();
            if (kids != null) {
                for (String kid : kids) {
                    if (kid.startsWith(".unpacked-")) {
                        deleteTree(oldFotu);
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
            // Orphan cleanup is housekeeping, never a render prerequisite.
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            final File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) deleteTree(k);
            }
        }
        f.delete();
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
     * @param filmStock  a SpektraLab film id, or a {@code fotu:} stock id
     *                   for the Fotufilm engine; null for the Phase 1 default
     * @param printStock paper id (SpektraLab path), or the Fotufilm medium
     *                   when the caller picked one; null for the Phase 1
     *                   default. A medium the stock does not ship falls
     *                   back to the stock's default medium.
     * @return the album Uri of the finished picture
     * @throws IOException on any failure: missing file, engine refusal,
     *                     export failure, or album write failure
     */
    public static Uri render(Context context, String sourcePath,
                             String filmStock, String printStock) throws IOException {
        return render(context, sourcePath, filmStock, printStock,
                DevelopTemp.neutral());
    }

    /**
     * Renders one captured original at a temperature profile (Phase 4,
     * weather-develop): the SpektraLab path applies the profile's grain
     * factor, the Fotufilm path its contrast offset. The 3-argument
     * render above uses the neutral profile (20 C, grain x1.00), so the
     * camera's immediate render behaves exactly as before.
     *
     * @param profile the develop run's temperature profile, never null
     */
    public static Uri render(Context context, String sourcePath,
                             String filmStock, String printStock,
                             DevelopTemp.Profile profile) throws IOException {
        // Phase 5 (defects): a shot with no roll gets a fresh solo seed
        // and the live defect settings; a roll frame should use the
        // 7-argument overload below with its stored seed instead.
        return render(context, sourcePath, filmStock, printStock, profile,
                "solo-" + System.currentTimeMillis(), -1, 0,
                FilmDefects.Settings.read(context));
    }

    /**
     * Phase 5 (defects): the full render entry. The defect overlay runs
     * on the finished JPEG after export -- after the session is closed
     * and the pool is trimmed on the SpektraLab path -- and before the
     * album write, so the album only ever receives the defected file.
     * The settings are a per-run snapshot (the develop service reads
     * them once, like the temperature profile), never live prefs.
     *
     * @param defectSeed   the frame's stored seed ("rollId_frameIndex")
     * @param frameIndex   the frame's index in its roll, or -1 with no roll
     * @param frameCount   the roll's size, or 0 with no roll
     * @param defects      the defect settings for this render, never null
     */
    public static Uri render(Context context, String sourcePath,
                             String filmStock, String printStock,
                             DevelopTemp.Profile profile, String defectSeed,
                             int frameIndex, int frameCount,
                             FilmDefects.Settings defects) throws IOException {
        if (profile == null) throw new IllegalArgumentException("profile is null");
        if (defects == null) throw new IllegalArgumentException("defects is null");
        if (context == null) throw new IllegalArgumentException("context is null");
        if (sourcePath == null || sourcePath.isEmpty()) {
            throw new IllegalArgumentException("sourcePath is empty");
        }
        final File source = new File(sourcePath);
        if (!source.isFile()) throw new IOException("原图不见了：" + sourcePath);
        final boolean fotu = filmStock != null && FotuFilm.isFotu(filmStock);
        final String film = (filmStock == null || filmStock.isEmpty()) ? DEFAULT_FILM : filmStock;
        final String paper = (printStock == null || printStock.isEmpty()) ? DEFAULT_PAPER : printStock;
        final SpektraLabEngine engine = sharedEngine;
        if (!fotu && engine == null) {
            throw new IllegalStateException("渲染引擎未就绪：请从主界面重新进入相机。");
        }
        // The process-wide gate (see tryClaimRender): at most one render
        // in flight, whatever path it came from. A second call fails
        // loudly instead of queueing -- the camera and the develop
        // service are one shot at a time, and a silent wait would look
        // like a hung shutter.
        if (!tryClaimRender()) {
            throw new IllegalStateException("已有渲染在进行，请等它完成。");
        }
        try {
            if (fotu) {
                return renderFotuLocked(context, source, film, paper, profile,
                        defectSeed, frameIndex, frameCount, defects);
            }
            return renderLocked(context, engine, source, film, paper, profile,
                    defectSeed, frameIndex, frameCount, defects);
        } finally {
            releaseRender();
        }
    }

    /**
     * The Fotufilm branch: one process call, then the same album write as
     * the SpektraLab path.
     *
     * <p>Mirrors MainActivity.fotuDevelopFrom, with the editor's state
     * replaced by its at-rest defaults: the caller's medium when the
     * stock allows it (else the stock's default medium --
     * FotuFilm.defaultMedium: the screen for a direct-read stock, else
     * crystal-archive), every adjustment at its neutral value,
     * FOTU_JPEG_Q, and the stock's native frame-gauge slot. The cfg
     * skeleton must exist for that stock+medium, or
     * the failure says so instead of dying inside the native call.
     * maxEdge is 0 (keep the photograph's own size), the same "full" the
     * SpektraLab path exports at; a frame the float chain cannot hold
     * returns 4 and is reported as out-of-memory, exactly as the editor
     * reports it.
     *
     * <p>Locking: the caller already holds the process render gate (see
     * {@link #tryClaimRender}), and process() takes
     * FotuFilm.RENDER_LOCK itself, so no two renders in this process can
     * overlap. MainActivity's private FOTU_HOST_LOCK is the editor's own
     * outer lock for its canvas-vs-shelf overlap and is not reachable (or
     * needed) here: the camera and the develop service are the only other
     * callers, and both go through this gate.
     */
    private static Uri renderFotuLocked(Context context, File source,
                                        String filmStock, String paper,
                                        DevelopTemp.Profile profile,
                                        String defectSeed, int frameIndex,
                                        int frameCount,
                                        FilmDefects.Settings defects) throws IOException {
        final String id = FotuFilm.idOf(filmStock);
        final String root;
        try {
            root = ensureFotuRoot(context);
        } catch (IOException e) {
            throw new IOException("fotufilm 资源解不开：" + e.getMessage(), e);
        }
        // Linkage: the paper slot carries the Fotufilm medium when the
        // caller picked one (camera medium sheet, home medium picker);
        // anything else (a SpektraLab paper id, a stale pick) falls back
        // to the stock's default medium. Both checks matter: the medium
        // must be in the stock's availability list and its cfg skeleton
        // must exist. Direct-read stocks ship negative/cineon skeletons
        // that are not offered media, so cfg existence alone is not proof
        // that a stored medium is valid for the stock.
        String medium = FotuFilm.defaultMedium(id);
        if (paper != null && !paper.isEmpty() && !paper.equals(medium)
                && FotuFilm.isMediumAllowed(id, paper)
                && new File(root + "/cfg/" + id + "/" + paper
                        + "/config.f32").isFile()) {
            medium = paper;
        }
        final String prefix = root + "/cfg/" + id + "/" + medium + "/";
        if (!new File(prefix, "config.f32").isFile()) {
            throw new IOException("这套胶片没有「" + FotuFilm.mediumLabel(medium)
                    + "」的骨架（cfg/" + id + "/" + medium + "）");
        }
        final File out = new File(context.getCacheDir(),
                "fotu-" + System.currentTimeMillis() + ".jpg");
        // Phase 4 (weather-develop): the temperature's contrast offset,
        // kept tiny and on the editor's own at-rest adjustments
        // (gradeGain +c, gradeLift -c/2, highlights +c, shadows -c).
        // Saturation is the exception to "zero at rest": it is a
        // multiplier, so its neutral value is 1. Passing 0 here made
        // every camera/develop Fotufilm frame monochrome.
        // Fotufilm has no grain parameter in process(), so the grain
        // factor is not applied here -- see DevelopTemp's note.
        final float contrast = profile.contrastOffset;
        // Match the editor's stock-native gauge. Empty slots made the host
        // fall back to 24 mm for every stock: close for 135, but wrong for
        // the Super 35 motion stocks and the two Instax sheets, whose
        // grain/halation/MTF scale from this short side.
        final String slots = String.format(Locale.US, "mm:%.2f",
                FotuFilm.defaultFrameShortMm(id));
        // A camera DNG must not go to the Fotufilm host as a raw: its
        // LibRaw decode auto-brightens our DngCreator files (no
        // BaselineExposure/ProfileToneCurve it understands) and the
        // frame comes back washed out -- confirmed on device,
        // LomoChrome Turquoise at 1x pale, zoom JPEG fine. Decode
        // through the SpektraLab engine first, the same decode the
        // SpektraLab branch renders from, and feed the host an SDR
        // PNG. JPEG sources (zoom segments) are already SDR and go
        // direct, untouched. The editor's imported-DNG path is
        // upstream behaviour and is not changed here.
        File feed = source;
        File decoded = null;
        if (source.getName().toLowerCase(Locale.US).endsWith(".dng")) {
            try {
                decoded = decodeDngToSdrPng(context, source);
                feed = decoded;
            } catch (Throwable t) {
                Log.w(TAG, "DNG SDR decode failed, feeding raw direct: "
                        + t.getMessage());
                decoded = null;
                feed = source;
            }
        }
        final int rc;
        try {
            rc = FotuFilm.process(root, prefix, feed.getAbsolutePath(),
                    out.getAbsolutePath(), id, FotuFilm.mediumBin(medium), 0,
                    FotuFilm.SCREEN.equals(medium),
                    0f, contrast, -contrast, 1f, 0f, FOTU_JPEG_Q,
                    0f, 0f, 0f, -contrast / 2f, contrast,
                    0f, 0f, fotuTableCache(context), null, 0f, slots);
        } finally {
            if (decoded != null) decoded.delete();
        }
        if (rc != 0) {
            out.delete();
            if (rc == 3) throw new IOException("已取消");
            if (rc == 4) throw new IOException("内存不足：这张图对 fotufilm 链来说太大"
                    + "（整幅浮点解码要一次装下）。关掉其它应用再试，或换 SpektraLab 引擎的胶片导出");
            throw new IOException("fotufilm 渲染失败（返回 " + rc + "）");
        }
        // Phase 5 (defects): overlay on the finished JPEG, before the
        // album write. A failed overlay leaves the clean file in place.
        FilmDefects.applyToFile(out, defects, defectSeed, frameIndex, frameCount);
        return saveToAlbum(context, out,
                "SpektraLab_" + System.currentTimeMillis() + ".jpg");
    }

    /**
     * Decode a camera DNG to a full-size SDR PNG through the shared
     * SpektraLab engine -- the same openRawSession decode (same caps,
     * same ProPhoto/no-CCTF params) the SpektraLab branch renders
     * from, so both engines start from the same pixels. The source
     * tier is copied out in bands and streamed into the PNG, so no
     * full-frame bitmap is ever allocated; the session is closed and
     * the pool trimmed on every path, and a partial file is deleted
     * before the failure propagates (the caller then falls back to
     * feeding the DNG direct). Pixels come out upright, as the
     * engine's export does (Orientation 1), so the PNG needs no
     * EXIF. The vendor display profile, when the DNG carries one,
     * is applied exactly as the editor's original view applies it.
     */
    private static File decodeDngToSdrPng(Context context, File source)
            throws Exception {
        ensureBound(context);
        final SpektraLabEngine engine = sharedEngine;
        if (engine == null) throw new IOException("渲染引擎未就绪");
        try {
            SpektraLabEngine.clearRawCache();
        } catch (Throwable ignored) {
        }
        zeroCaptureGlobals();
        final File png = new File(context.getCacheDir(),
                "fotu-sdr-" + System.currentTimeMillis() + ".png");
        SpektraLabEngine.Session session = null;
        boolean ok = false;
        try {
            session = engine.openRawSession(source.getAbsolutePath(),
                    buildParams(context, null, DEFAULT_PAPER, 1f, true),
                    sharedMaxPixels, sharedMaxLongEdge);
            final int[] dims = session.exportSource(EXPORT_TIER);
            if (dims == null || dims.length < 2 || dims[0] <= 0 || dims[1] <= 0) {
                throw new IOException("DNG 解码没有返回尺寸");
            }
            // Same order as MainActivity.exportSourceBitmap: the frame
            // exists first, then the display rule, then the copy that
            // applies it.
            SpektraLabEngine.setSourceToneCurve(
                    SpektraLabEngine.sourceDisplayProfile(
                            source.getAbsolutePath()));
            SpektraLabEngine.setSourceDisplayEv(0, false);
            writePngBands(session, dims[0], dims[1], png);
            ok = true;
            return png;
        } finally {
            try {
                SpektraLabEngine.setSourceDisplayEv(0, false);
            } catch (Throwable ignored) {
            }
            try {
                SpektraLabEngine.setSourceToneCurve(null);
            } catch (Throwable ignored) {
            }
            if (session != null) {
                try {
                    session.close();
                } catch (Throwable ignored) {
                }
            }
            try {
                engine.trimPool();
            } catch (Throwable ignored) {
            }
            if (!ok) png.delete();
        }
    }

    /** Stream the session's current source frame into an 8-bit RGB
     *  PNG, a band of rows at a time. Filter-none rows and fastest
     *  deflate: the file is a temp hand-off to the Fotufilm host
     *  (which accepts PNG by path), deleted right after the render,
     *  so size matters less than not holding a full bitmap. */
    private static void writePngBands(SpektraLabEngine.Session session,
                                      int w, int h, File png)
            throws IOException {
        final int band = Math.max(1, Math.min(h, 64));
        final int[] argb = new int[w * band];
        final byte[] row = new byte[1 + w * 3];
        final Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        try (OutputStream out = new java.io.BufferedOutputStream(
                new FileOutputStream(png), 1 << 16)) {
            out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G',
                    0x0D, 0x0A, 0x1A, 0x0A});
            final byte[] ihdr = new byte[13];
            putInt(ihdr, 0, w);
            putInt(ihdr, 4, h);
            ihdr[8] = 8;   // bit depth
            ihdr[9] = 2;   // colour type: truecolour RGB
            writePngChunk(out, "IHDR", ihdr, 0, ihdr.length);
            final byte[] compressed = new byte[1 << 16];
            for (int y = 0; y < h; y += band) {
                final int n = Math.min(band, h - y);
                if (session.copyArgbRange(argb, y, n) != w * n) {
                    throw new IOException("DNG 解码像素拷贝不完整（行 " + y + "）");
                }
                for (int r = 0; r < n; r++) {
                    row[0] = 0;   // filter: none
                    int o = 1;
                    final int base = r * w;
                    for (int x = 0; x < w; x++) {
                        final int px = argb[base + x];
                        row[o++] = (byte) (px >> 16);
                        row[o++] = (byte) (px >> 8);
                        row[o++] = (byte) px;
                    }
                    deflater.setInput(row);
                    while (!deflater.needsInput()) {
                        final int c = deflater.deflate(compressed);
                        if (c > 0) writePngChunk(out, "IDAT", compressed, 0, c);
                    }
                }
            }
            deflater.finish();
            while (!deflater.finished()) {
                final int c = deflater.deflate(compressed);
                if (c > 0) writePngChunk(out, "IDAT", compressed, 0, c);
            }
            writePngChunk(out, "IEND", compressed, 0, 0);
        } finally {
            deflater.end();
        }
    }

    private static void putInt(byte[] b, int off, int v) {
        b[off] = (byte) (v >> 24);
        b[off + 1] = (byte) (v >> 16);
        b[off + 2] = (byte) (v >> 8);
        b[off + 3] = (byte) v;
    }

    private static void writePngChunk(OutputStream out, String type,
                                      byte[] data, int off, int len)
            throws IOException {
        final byte[] head = new byte[8];
        putInt(head, 0, len);
        for (int i = 0; i < 4; i++) head[4 + i] = (byte) type.charAt(i);
        out.write(head);
        if (len > 0) out.write(data, off, len);
        final CRC32 crc = new CRC32();
        crc.update(head, 4, 4);
        if (len > 0) crc.update(data, off, len);
        final byte[] tail = new byte[4];
        putInt(tail, 0, (int) crc.getValue());
        out.write(tail);
    }


/** Capture sharpen/denoise are process-global native decode
     *  state the editor sets for its imports; a camera/develop
     *  decode must not silently inherit them. No getter exists, so
     *  zero here and the editor re-applies before its next import. */
    private static void zeroCaptureGlobals() {
        try { SpektraLabEngine.setCaptureSharpen(0f, 0f, 0f); }
        catch (Throwable ignored) { }
        try { SpektraLabEngine.setDenoise(0f, 0f); }
        catch (Throwable ignored) { }
    }

    /** The Fotufilm cfg tree: filesDir/pack-fotu/fotufilm, unpacked by
     *  AssetPack -- the same root MainActivity.ensureFotuRoot() returns,
     *  so camera/develop renders read the identical skeletons the
     *  editor does. Called only while the process render gate is held
     *  (see {@link #tryClaimRender}); AssetPack serialises its own
     *  unpack internally. */
    private static String ensureFotuRoot(Context context) throws IOException {
        final File pack = app.spektralab.engine.AssetPack.ensure(context, "fotu");
        cleanupOrphanTrees(context);
        return new File(pack, "fotufilm").getAbsolutePath();
    }

    /** MainActivity.fotuTableCache, verbatim: the Halide table cache under
     *  the cache dir, capped at FOTU_TABLE_CACHE_MAX files, oldest first. */
    private static String fotuTableCache(Context context) {
        final File dir = new File(context.getCacheDir(), "fotu-tables");
        if (!dir.isDirectory() && !dir.mkdirs()) return null;
        final File[] files = dir.listFiles();
        if (files != null && files.length > FOTU_TABLE_CACHE_MAX) {
            java.util.Arrays.sort(files,
                    (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = 0; i < files.length - FOTU_TABLE_CACHE_MAX; ++i) files[i].delete();
        }
        return dir.getAbsolutePath();
    }

    private static Uri renderLocked(Context context, SpektraLabEngine engine,
                                    File source, String film, String paper,
                                    DevelopTemp.Profile profile,
                                    String defectSeed, int frameIndex,
                                    int frameCount,
                                    FilmDefects.Settings defects) throws IOException {
        final String lowerName = source.getName().toLowerCase(Locale.US);
        final boolean raw = lowerName.endsWith(".dng");
        final boolean jpeg = lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg");
        if (!raw && !jpeg) {
            throw new IOException("不支持的原图格式：" + source.getName()
                    + "（Phase 1 只接受 DNG 或 JPEG）");
        }
        final String params = buildParams(context, film, paper, profile.grainFactor, raw);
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
                zeroCaptureGlobals();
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
        // Phase 5 (defects): the session is closed and the pool is
        // trimmed, so the defect bitmap is the only large allocation
        // alive. Overlay on the finished JPEG, then the album write.
        // A failed overlay leaves the clean file in place. A
        // RuntimeException from the album write is wrapped exactly as
        // the old in-try return did.
        try {
            FilmDefects.applyToFile(tmp, defects, defectSeed, frameIndex, frameCount);
            return saveToAlbum(context, tmp,
                    "SpektraLab_" + System.currentTimeMillis() + ".jpg");
        } catch (RuntimeException e) {
            throw new IOException("渲染失败：" + String.valueOf(e.getMessage()), e);
        }
    }

    /**
     * The open paramsJson, built exactly as MainActivity.loadRawImage builds
     * it: the film key is omitted when there is no film (the engine keeps its
     * own default), and Locale.US so a comma-decimal locale cannot corrupt
     * the JSON (SL-261121-130E). Phase 4 adds grain_amount: the develop
     * run's temperature grain factor on the engine's own 0-2 scale (its
     * rest default is 1.0); the value is clamped here, never trusted from
     * the caller.
     */
    private static String buildParams(Context context, String film, String paper,
                                      float grainFactor, boolean raw) {
        final String filmField = (film == null || film.isEmpty()) ? ""
                : String.format(Locale.US, "\"film_stock\":\"%s\",", film);
        // Sentinels are UI ideas, not profile files: the engine reads
        // print_stock as a filename and refuses '__scan__'/'__di__'
        // (editor: spkPaperForEngine). Slide/no-paper renders scan
        // the film; DI scans the negative.
        final boolean scanMedium = FilmPresets.PAPER_SCAN.equals(paper);
        final boolean diMedium = "__di__".equals(paper);
        final boolean positive = film != null && FilmPresets.isPositive(context, film);
        final boolean scannedPositive = positive || scanMedium;
        final String enginePaper = (scanMedium || diMedium || paper == null
                || paper.isEmpty()) ? DEFAULT_PAPER : paper;
        // Weather grain multiplies the stock's own grain (editor
        // wireGrain), it does not replace it: Tri-X 1.70, HP5 1.49,
        // T-Max 100 0.74, Acros 0.64, colour stocks 1.
        final float grain = Math.max(0f, Math.min(2f,
                grainFactor * ownGrain(film)));
        // Source-aware input + meter, as the editor sends: RAW is
        // linear ProPhoto metered protect_highlights; a camera JPEG
        // is display sRGB and must not be metered a second time
        // (the engine default mean meter washes it grey).
        return String.format(Locale.US,
                "{%s\"print_stock\":\"%s\","
                        + "\"input_color_space\":\"%s\","
                        + "\"input_cctf_decoding\":%s,"
                        + "\"auto_exposure\":%s,"
                        + "\"auto_exposure_method\":\"%s\","
                        + "\"exposure_compensation_ev\":0,"
                        + "\"scan_film\":%s,\"scan_hdr_headroom\":0.0,"
                        + "\"digital_intermediate\":%s,"
                        + "\"output_color_space\":\"sRGB\","
                        + "\"output_cctf_encoding\":true,"
                        + "\"print_exposure\":%.2f,\"grain_amount\":%.3f,"
                        + "\"grain_sublayers_active\":%s,"
                        + "\"halation_amount\":1.000,\"glare_amount\":1.000,"
                        + "\"halation_headroom_ev\":4.00,"
                        + "\"extended_dynamic_range\":%s,"
                        + "\"film_format_mm\":36.0,"
                        + "\"preview_long_edge\":%d}",
                filmField, enginePaper,
                raw ? "ProPhoto RGB" : "sRGB", raw ? "false" : "true",
                raw ? "true" : "false",
                raw ? "protect_highlights" : "balanced",
                scannedPositive ? "true" : "false",
                (!scannedPositive && diMedium) ? "true" : "false",
                PRINT_EXPOSURE, grain,
                FilmPresets.isMonochrome(film) ? "false" : "true",
                "ilford_multigrade_iv_rc".equals(enginePaper) ? "false" : "true",
                PREVIEW_LONG_EDGE);
    }

    /** Editor ownGrain: B&W stocks' published granularity scale. */
    private static float ownGrain(String film) {
        if (film == null) return 1f;
        switch (film) {
            case "kodak_tri_x_400": return 1.70f;
            case "ilford_hp5_plus_400": return 1.49f;
            case "kodak_tmax_100": return 0.74f;
            case "fujifilm_neopan_acros_100_ii": return 0.64f;
            default: return 1f;
        }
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
        final Bitmap decoded = BitmapFactory.decodeFile(source.getAbsolutePath(), opts);
        if (decoded == null) throw new IOException("JPEG 解码失败：" + source.getName());
        // Phase 6 orientation: BitmapFactory ignores the EXIF
        // orientation, so a portrait JPEG original would develop
        // sideways and export as Orientation 1 (the engine's export
        // always claims top-left -- see export_metadata.hpp). Rotate
        // the pixels into display orientation before lifting them.
        Bitmap bitmap = rotateBitmapForExif(source, decoded);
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

    /** Rotate a decoded JPEG bitmap into display orientation, from its
     *  EXIF tag (1 when absent). The same 8-value Matrix mapping as
     *  FilmDefects.normalizeOrientation and MainActivity
     *  .rotateForOrientation, kept as a local copy: this path must not
     *  fail the render when the rotation itself fails, so a failure
     *  returns the input bitmap (a sideways render beats a lost shot),
     *  where FilmDefects' copy returns null (its caller skips the
     *  overlay instead). The input is recycled when a rotated copy is
     *  made, never otherwise. */
    private static Bitmap rotateBitmapForExif(File source, Bitmap bitmap) {
        final int orientation;
        try {
            final ExifInterface exif =
                    new ExifInterface(source.getAbsolutePath());
            orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL);
        } catch (Throwable ignored) {
            return bitmap;
        }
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
            if (rotated == null || rotated == bitmap) return bitmap;
            bitmap.recycle();
            return rotated;
        } catch (Throwable t) {
            Log.w(TAG, "orientation rotate failed: " + t.getMessage());
            return bitmap;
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
                // Phase 6: the staging file has served its purpose --
                // the album holds the bytes now. A render a frame used
                // to leave its tmp behind (phase1-*.jpg / fotu-*.jpg),
                // one per shot, until the launch sweep caught it.
                tmp.delete();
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
                    // Phase 6: same staging cleanup as the album path.
                    tmp.delete();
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
