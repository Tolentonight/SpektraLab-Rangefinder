package app.spektralab;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Phase 2: the film-roll store -- the whole realistic-mode state machine,
 * persisted as one rigorous local JSON index (the spec allows Room or a
 * rigorous JSON index; JSON wins here because this build has no Gradle and
 * no annotation processing, so Room would need a hand-wired processor).
 *
 * <p>One file, {@code filesDir/filmrolls/rolls.json}, holds every roll and
 * its frames. Writes are atomic: the new index is written to
 * {@code rolls.json.tmp}, fsynced, then renamed over the old one, so a kill
 * mid-write leaves the previous good index intact. All public methods take
 * a Context, ensure the index is loaded, and serialise on one static lock,
 * so a roll survives killing the app or restarting the phone with its
 * progress intact. Failures are loud (IOException / IllegalStateException),
 * never silent.
 *
 * <p>The film is a render-time parameter, not a capture-time one: the
 * original is just a DNG/JPEG, so the roll's film can be switched any time
 * before developing starts, and the whole roll develops with the film it
 * carries when the scan runs.
 */
public final class FilmRollStore {

    private static final String TAG = "FilmRollStore";

    // Roll statuses (the spec's state machine).
    public static final String STATUS_SHOOTING = "SHOOTING";
    public static final String STATUS_READY_TO_DEVELOP = "READY_TO_DEVELOP";
    public static final String STATUS_DEVELOPING = "DEVELOPING";
    public static final String STATUS_DEVELOPED = "DEVELOPED";

    /** Test-only roll size for a fast full-flow check on device. */
    public static final int SIZE_TEST = 3;

    /** Multi-roll: the roll page holds at most this many rolls. One roll
     *  shoots at a time; finished rolls (ready / developing / developed)
     *  stay on the shelf instead of vanishing when the next roll starts.
     *  Loading a sixth roll retires the oldest DEVELOPED roll (its
     *  finished photos already live in the album; its latent originals
     *  go with it, so it can no longer be re-developed). */
    public static final int MAX_ROLLS = 5;

    /** The roll createRoll just retired to make room, if any (its stored
     *  display name, for the caller's toast). Reset on every call. */
    public static String lastAutoDroppedRollName = null;

    private static final String PREFS = "film_mode";
    private static final String KEY_REALISTIC = "realistic_mode";
    private static final String KEY_FILM = "film_preset";
    private static final String KEY_DEVELOP_FAST = "develop_fast";
    /** Detail pass: which render engine the camera shoots with. 0 is the
     *  SpektraLab engine (FilmPresets, 22 films); 1 is Fotufilm
     *  (FotuFilm.readCatalog, 47 stocks). The film for each engine is kept
     *  separately so switching engines never loses the other engine's
     *  choice. */
    public static final int ENGINE_SPEKTRALAB = 0;
    public static final int ENGINE_FOTUFILM = 1;
    private static final String KEY_ENGINE = "engine";
    private static final String KEY_FILM_FOTU = "film_preset_fotu";
    /** The paper/base the camera's shooting selection prints on. The
     *  home editor never writes this key (camera-owns-shooting): an
     *  editor pick changes only the photo on screen. Null means
     *  "follow the film": the paper is the film's declared paper from
     *  the catalogue. */
    private static final String KEY_PAPER = "paper_preset";
    /** True (default) while the paper follows the film; false once the
     *  user picks a paper by hand on either page. */
    private static final String KEY_PAPER_AUTO = "paper_auto";

    private static final String DIR = "filmrolls";
    private static final String INDEX = "rolls.json";

    private static final Object LOCK = new Object();
    private static boolean loaded = false;
    private static final List<FilmRoll> rolls = new ArrayList<>();

    private FilmRollStore() {
    }

    // ------------------------------------------------------------------
    // Model.
    // ------------------------------------------------------------------

    /** One roll of film. */
    public static final class FilmRoll {
        public final String rollId;
        public String name;
        public String filmStock;
        public String printStock;
        public final int size;
        public int currentCount;
        public String status;
        public final long createdAt;
        /** Epoch ms when the develop countdown ends (0 = not developing). */
        public long developEndsAt;
        /** The countdown length this run uses (for the 10x rescale). */
        public long developTotalMs;
        /** True once the countdown finished; the scan then resumes alone. */
        public boolean developDone;
        /** Phase 4 (weather-develop): true once the user confirmed the
         *  finished roll ("确认出片"). A confirmed roll can still be
         *  re-developed, which clears this flag. */
        public boolean developConfirmed;
        /** Phase 6 (D2): the develop conditions this roll started with,
         *  recorded once when its develop began (DarkroomActivity
         *  .startDevelop) so an export can stamp the develop day's
         *  temperature and weather instead of the export day's. NaN /
         *  null = recorded before snapshots existed (old rolls) or never
         *  started. A resume never overwrites these. */
        public float devTempC = Float.NaN;
        public String weatherCondition;
        public float weatherTempC = Float.NaN;
        public String weatherPeriod;
        public final List<ShotFrame> frames = new ArrayList<>();

        public FilmRoll(String rollId, String name, String filmStock, String printStock,
                        int size, int currentCount, String status, long createdAt) {
            this.rollId = rollId;
            this.name = name;
            this.filmStock = filmStock;
            this.printStock = printStock;
            this.size = size;
            this.currentCount = currentCount;
            this.status = status;
            this.createdAt = createdAt;
        }

        JSONObject toJson() throws JSONException {
            final JSONObject j = new JSONObject();
            j.put("rollId", rollId);
            j.put("name", name);
            j.put("filmStock", filmStock);
            j.put("printStock", printStock);
            j.put("size", size);
            j.put("currentCount", currentCount);
            j.put("status", status);
            j.put("createdAt", createdAt);
            j.put("developEndsAt", developEndsAt);
            j.put("developTotalMs", developTotalMs);
            j.put("developDone", developDone);
            j.put("developConfirmed", developConfirmed);
            // Phase 6 (D2): only written when recorded -- JSONObject
            // rejects NaN, and a missing key reads back as "not stored".
            if (!Float.isNaN(devTempC)) j.put("devTempC", devTempC);
            if (weatherCondition != null) j.put("weatherCondition", weatherCondition);
            if (!Float.isNaN(weatherTempC)) j.put("weatherTempC", weatherTempC);
            if (weatherPeriod != null) j.put("weatherPeriod", weatherPeriod);
            final JSONArray arr = new JSONArray();
            for (ShotFrame f : frames) arr.put(f.toJson());
            j.put("frames", arr);
            return j;
        }

        static FilmRoll fromJson(JSONObject j) throws JSONException {
            final FilmRoll r = new FilmRoll(
                    j.getString("rollId"),
                    j.optString("name", ""),
                    j.optString("filmStock", "kodak_portra_400"),
                    j.optString("printStock", "kodak_portra_endura"),
                    j.optInt("size", 36),
                    j.optInt("currentCount", 0),
                    j.optString("status", STATUS_SHOOTING),
                    j.optLong("createdAt", 0));
            r.developEndsAt = j.optLong("developEndsAt", 0);
            r.developTotalMs = j.optLong("developTotalMs", 0);
            r.developDone = j.optBoolean("developDone", false);
            r.developConfirmed = j.optBoolean("developConfirmed", false);
            // Phase 6 (D2): absent on rolls written before snapshots
            // existed -- optDouble's NaN default reads back as "not
            // stored", so an old rolls.json still loads.
            r.devTempC = (float) j.optDouble("devTempC", Double.NaN);
            r.weatherCondition = j.optString("weatherCondition", null);
            r.weatherTempC = (float) j.optDouble("weatherTempC", Double.NaN);
            r.weatherPeriod = j.optString("weatherPeriod", null);
            final JSONArray arr = j.optJSONArray("frames");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    r.frames.add(ShotFrame.fromJson(arr.getJSONObject(i)));
                }
            }
            return r;
        }
    }

    /** One exposed frame: an original that has not been developed yet. */
    public static final class ShotFrame {
        public final String frameId;
        public final String rollId;
        public final int frameIndex;
        public final String originalPath;
        /** Album Uri of the finished photo, null until this frame is scanned. */
        public String finishedUri;
        /** Why this frame's last scan failed, null when it never failed
         *  (S-17: a failed frame no longer stalls the whole roll -- the
         *  scan records the reason and moves on, and a re-develop
         *  retries every frame whose finishedUri is still null). */
        public String failedReason;
        public final String seed;
        /** True once this frame's latent original has been deleted by the
         *  negatives manager. The finished photo in the album is untouched,
         *  but the frame can no longer be re-developed. */
        public boolean originalCleared;

        public ShotFrame(String frameId, String rollId, int frameIndex,
                         String originalPath, String finishedUri, String seed) {
            this.frameId = frameId;
            this.rollId = rollId;
            this.frameIndex = frameIndex;
            this.originalPath = originalPath;
            this.finishedUri = finishedUri;
            this.seed = seed;
            this.originalCleared = false;
        }

        JSONObject toJson() throws JSONException {
            final JSONObject j = new JSONObject();
            j.put("frameId", frameId);
            j.put("rollId", rollId);
            j.put("frameIndex", frameIndex);
            j.put("originalPath", originalPath);
            j.put("finishedUri", finishedUri == null ? JSONObject.NULL : finishedUri);
            j.put("failedReason", failedReason == null ? JSONObject.NULL : failedReason);
            j.put("seed", seed);
            j.put("originalCleared", originalCleared);
            return j;
        }

        static ShotFrame fromJson(JSONObject j) throws JSONException {
            final ShotFrame f = new ShotFrame(
                    j.getString("frameId"),
                    j.optString("rollId", ""),
                    j.optInt("frameIndex", 0),
                    j.optString("originalPath", ""),
                    j.isNull("finishedUri") ? null : j.optString("finishedUri", null),
                    j.optString("seed", ""));
            f.originalCleared = j.optBoolean("originalCleared", false);
            f.failedReason = j.isNull("failedReason") ? null : j.optString("failedReason", null);
            return f;
        }
    }

    // ------------------------------------------------------------------
    // Preferences (the mode switch and the defaults a new roll starts with).
    // ------------------------------------------------------------------

    public static boolean isRealisticMode(Context ctx) {
        return prefs(ctx).getBoolean(KEY_REALISTIC, false);
    }

    public static void setRealisticMode(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_REALISTIC, on).apply();
    }

    /** The shooting selection (film / engine / paper / paper-auto) is
     *  owned by the camera page: only the camera writes these keys.
     *  The home editor never writes them -- an editor pick changes only
     *  the photo on screen. A shot carries its own film/paper to the
     *  editor in the result intent; the editor adopts the pair for that
     *  photo and never for the next shot. */
    public static String getFilmPreset(Context ctx) {
        return prefs(ctx).getString(KEY_FILM, "kodak_portra_400");
    }

    public static void setFilmPreset(Context ctx, String film) {
        prefs(ctx).edit().putString(KEY_FILM, film).apply();
    }

    /** Detail pass: the render engine the camera shoots with (0 SpektraLab,
     *  1 Fotufilm). Derived from the stock id wherever a film is chosen, so
     *  the home strip and the camera can never disagree about it. */
    public static int getEngine(Context ctx) {
        return prefs(ctx).getInt(KEY_ENGINE, ENGINE_SPEKTRALAB);
    }

    public static void setEngine(Context ctx, int engine) {
        prefs(ctx).edit().putInt(KEY_ENGINE,
                engine == ENGINE_FOTUFILM ? ENGINE_FOTUFILM : ENGINE_SPEKTRALAB).apply();
    }

    /** The Fotufilm stock the camera shoots with, stored with its "fotu:"
     *  prefix (self-describing, like the engine-1 ids). Null until the user
     *  first picks a Fotufilm stock; callers fall back to the catalog's
     *  first stock then. */
    public static String getFotuFilmPreset(Context ctx) {
        return prefs(ctx).getString(KEY_FILM_FOTU, null);
    }

    public static void setFotuFilmPreset(Context ctx, String film) {
        prefs(ctx).edit().putString(KEY_FILM_FOTU, film).apply();
    }

    /** The hand-picked paper/base id, or null while the paper follows the
     *  film (see {@link #isPaperAuto}). */
    public static String getPaperPreset(Context ctx) {
        return prefs(ctx).getString(KEY_PAPER, null);
    }

    public static void setPaperPreset(Context ctx, String paper) {
        prefs(ctx).edit().putString(KEY_PAPER, paper).apply();
    }

    /** True while the paper follows the film's declared paper. */
    public static boolean isPaperAuto(Context ctx) {
        return prefs(ctx).getBoolean(KEY_PAPER_AUTO, true);
    }

    public static void setPaperAuto(Context ctx, boolean auto) {
        prefs(ctx).edit().putBoolean(KEY_PAPER_AUTO, auto).apply();
    }

    /** The paper the current selection actually prints on: the hand-picked
     *  paper when the user chose one and it still fits the film, else the
     *  film's declared paper. A slide film (no declared paper) resolves to
     *  {@link app.spektralab.FilmPresets#PAPER_SCAN}: it is scanned, not
     *  printed. Never null. */
    public static String effectivePaper(Context ctx, String filmStock) {
        final String declared = app.spektralab.FilmPresets.declaredPaper(ctx, filmStock);
        if (!isPaperAuto(ctx)) {
            final String picked = getPaperPreset(ctx);
            if (picked != null && !picked.isEmpty()
                    && app.spektralab.FilmPresets.paperExists(ctx, picked)
                    && app.spektralab.FilmPresets.paperFitsFilm(picked,
                            app.spektralab.FilmPresets.isMonochrome(filmStock))) {
                return picked;
            }
        }
        if (declared != null) return declared;
        if (app.spektralab.FilmPresets.isPositive(ctx, filmStock)) {
            return app.spektralab.FilmPresets.PAPER_SCAN;
        }
        return app.spektralab.FilmPresets.DEFAULT_PAPER;
    }

    /** The film the next shot (or the next roll) uses, for the active
     *  engine. The caller supplies the Fotufilm fallback (the catalog's
     *  first stock) because this store does not read the catalog. */
    public static String getActiveFilmPreset(Context ctx, String fotuFallback) {
        if (getEngine(ctx) == ENGINE_FOTUFILM) {
            final String f = getFotuFilmPreset(ctx);
            return (f == null || f.isEmpty()) ? fotuFallback : f;
        }
        return getFilmPreset(ctx);
    }

    public static boolean isDevelopFast(Context ctx) {
        return prefs(ctx).getBoolean(KEY_DEVELOP_FAST, false);
    }

    public static void setDevelopFast(Context ctx, boolean fast) {
        prefs(ctx).edit().putBoolean(KEY_DEVELOP_FAST, fast).apply();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------
    // Lifecycle / disk.
    // ------------------------------------------------------------------

    /** Load the index if it has not been loaded in this process yet. */
    public static void init(Context ctx) throws IOException {
        ensureLoaded(ctx);
    }

    private static void ensureLoaded(Context ctx) throws IOException {
        synchronized (LOCK) {
            if (!loaded) {
                loadLocked(ctx);
                loaded = true;
            }
        }
    }

    private static void loadLocked(Context ctx) throws IOException {
        rolls.clear();
        final File f = indexFile(ctx);
        if (!f.exists()) return;
        try {
            loadIndexText(readFile(f));
            return;
        } catch (JSONException | IOException e) {
            // Phase 6: fall back to rolls.json.bak, written by saveLocked
            // after every successful save. Only when the backup is corrupt
            // too does the load throw. (v1 audit M-28: a truncated main
            // read used to throw directly without trying the backup;
            // the backup is the last good index, so it is tried the
            // same way -- and a failed fallback still throws the
            // original error below, so no corrupt state is adopted.)
            final File bak = new File(f.getParentFile(), INDEX + ".bak");
            if (bak.exists()) {
                rolls.clear();
                try {
                    loadIndexText(readFile(bak));
                    Log.w(TAG, "rolls.json corrupt, recovered from backup");
                    try {
                        saveLocked(ctx);
                    } catch (Throwable ignored) {
                        // The backup is loaded; healing the main file is
                        // best-effort and retried on the next save.
                    }
                    return;
                } catch (Throwable ignored) {
                    // The backup is broken too: fall through to the
                    // original error below.
                }
            }
            throw new IOException("胶卷记录损坏，无法读取（" + f.getAbsolutePath() + "）", e);
        }
    }

    private static void loadIndexText(String text) throws JSONException {
        final JSONObject root = new JSONObject(text);
        final JSONArray arr = root.optJSONArray("rolls");
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            rolls.add(FilmRoll.fromJson(arr.getJSONObject(i)));
        }
    }

    private static void saveLocked(Context ctx) throws IOException {
        final File dir = new File(ctx.getFilesDir(), DIR);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("建不出胶卷目录：" + dir.getAbsolutePath());
        }
        final File tmp = new File(dir, INDEX + ".tmp");
        final File dst = new File(dir, INDEX);
        final JSONObject root = new JSONObject();
        try {
            final JSONArray arr = new JSONArray();
            for (FilmRoll r : rolls) arr.put(r.toJson());
            root.put("version", 1);
            root.put("rolls", arr);
        } catch (JSONException e) {
            throw new IOException("胶卷记录序列化失败", e);
        }
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(tmp);
            out.write(root.toString().getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (IOException ignored) {
                }
            }
        }
        if (!tmp.renameTo(dst)) {
            throw new IOException("胶卷记录保存失败（rename）");
        }
        // Phase 6 (v1 audit S-07): the backup is updated only after
        // the main save succeeds, and only from the new, known-good
        // content. The old code copied the previous rolls.json into
        // .bak BEFORE the rename -- so the self-heal in loadLocked
        // (which calls saveLocked to rewrite a corrupt rolls.json)
        // first overwrote the good backup with the corrupt file it
        // was healing from, and a crash before the rename then left
        // both files corrupt. A failed backup never fails the save
        // itself. The .bak is a runtime file and is never committed.
        // (M-28) The backup is written through its own tmp file +
        // fsync + rename, not a direct copyFile overwrite: a kill
        // mid-copy used to leave a torn .bak behind.
        try {
            final File bakTmp = new File(dir, INDEX + ".bak.tmp");
            copyFile(dst, bakTmp);
            if (!bakTmp.renameTo(new File(dir, INDEX + ".bak"))) {
                bakTmp.delete();
                throw new IOException("rolls.json backup rename failed");
            }
        } catch (Throwable t) {
            Log.w(TAG, "rolls.json backup failed, saving anyway: " + t);
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        FileInputStream in = null;
        FileOutputStream out = null;
        try {
            in = new FileInputStream(src);
            out = new FileOutputStream(dst);
            final byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            out.getFD().sync();
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
            if (out != null) {
                try {
                    out.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static String readFile(File f) throws IOException {
        final StringBuilder sb = new StringBuilder();
        final char[] buf = new char[4096];
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            final InputStreamReader r = new InputStreamReader(in, StandardCharsets.UTF_8);
            int n;
            while ((n = r.read(buf)) != -1) sb.append(buf, 0, n);
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }
        return sb.toString();
    }

    private static File indexFile(Context ctx) {
        return new File(new File(ctx.getFilesDir(), DIR), INDEX);
    }

    /** The private directory holding this roll's originals (never the album). */
    public static File rollDir(Context ctx, String rollId) {
        return new File(new File(ctx.getFilesDir(), DIR), rollId);
    }

    // ------------------------------------------------------------------
    // Queries.
    // ------------------------------------------------------------------

    private static boolean isActive(String status) {
        return STATUS_SHOOTING.equals(status)
                || STATUS_READY_TO_DEVELOP.equals(status)
                || STATUS_DEVELOPING.equals(status);
    }

    /** The one roll currently in play (shooting / ready / developing), or null. */
    public static FilmRoll getActiveRoll(Context ctx) throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            for (FilmRoll r : rolls) {
                if (isActive(r.status)) return r;
            }
            return null;
        }
    }

    public static FilmRoll getRoll(Context ctx, String rollId) throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            return getRollLocked(rollId);
        }
    }

    private static FilmRoll getRollLocked(String rollId) {
        for (FilmRoll r : rolls) {
            if (r.rollId.equals(rollId)) return r;
        }
        return null;
    }

    /** All rolls, newest first (for the roll page). */
    public static List<FilmRoll> listRolls(Context ctx) throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            return new ArrayList<>(rolls);
        }
    }

    // ------------------------------------------------------------------
    // Mutations (each one persists immediately -- a kill loses nothing).
    // ------------------------------------------------------------------

    public static FilmRoll createRoll(Context ctx, String filmStock, String printStock, int size)
            throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            lastAutoDroppedRollName = null;
            // Only an unfinished roll blocks a new one: a roll that is
            // ready to develop (or developing, or developed) stays on the
            // shelf while the next roll shoots.
            for (FilmRoll r : rolls) {
                if (STATUS_SHOOTING.equals(r.status)) {
                    throw new IllegalStateException("已有未拍完的胶卷，先拍完或剪片。");
                }
            }
            if (size <= 0) throw new IllegalStateException("胶卷张数不对。");
            if (rolls.size() >= MAX_ROLLS) {
                FilmRoll oldestDeveloped = null;
                for (int i = rolls.size() - 1; i >= 0; i--) {
                    if (STATUS_DEVELOPED.equals(rolls.get(i).status)) {
                        oldestDeveloped = rolls.get(i);
                        break;
                    }
                }
                if (oldestDeveloped == null) {
                    throw new IllegalStateException(
                            "已满 5 卷：先把一卷送去冲洗，冲好后新建时会自动让掉最旧的已出片卷。");
                }
                lastAutoDroppedRollName = oldestDeveloped.name;
                dropRollLocked(ctx, oldestDeveloped);
            }
            final long now = System.currentTimeMillis();
            final String rollId = "roll-" + now;
            final String name = rollName(ctx, filmStock, size, now);
            final FilmRoll roll = new FilmRoll(rollId, name, filmStock, printStock,
                    size, 0, STATUS_SHOOTING, now);
            final File dir = rollDir(ctx, rollId);
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IOException("建不出胶卷目录：" + dir.getAbsolutePath());
            }
            rolls.add(0, roll);
            saveLocked(ctx);
            return roll;
        }
    }

    /** Remove a roll from the index and delete its private directory
     *  (latent originals). The finished photos already live in the
     *  album, so nothing the user can see is lost -- but the roll can
     *  no longer be re-developed. Callers hold LOCK. */
    private static void dropRollLocked(Context ctx, FilmRoll roll) throws IOException {
        rolls.remove(roll);
        deleteDir(rollDir(ctx, roll.rollId));
        saveLocked(ctx);
    }

    private static void deleteDir(File dir) {
        if (dir == null || !dir.exists()) return;
        final File[] kids = dir.listFiles();
        if (kids != null) {
            for (File kid : kids) {
                if (kid.isDirectory()) deleteDir(kid);
                else kid.delete();
            }
        }
        dir.delete();
    }

    /** Record one blind shot. Flips the roll to READY_TO_DEVELOP when full. */
    public static ShotFrame recordShot(Context ctx, String originalPath) throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            FilmRoll roll = null;
            for (FilmRoll r : rolls) {
                if (isActive(r.status)) {
                    roll = r;
                    break;
                }
            }
            if (roll == null) throw new IllegalStateException("没有进行中的胶卷。");
            if (!STATUS_SHOOTING.equals(roll.status)) {
                throw new IllegalStateException("本卷不在拍摄中。");
            }
            if (roll.currentCount >= roll.size) {
                throw new IllegalStateException("本卷已拍满。");
            }
            final int index = roll.currentCount;
            final ShotFrame frame = new ShotFrame(
                    "frame-" + roll.rollId + "-" + index, roll.rollId, index,
                    originalPath, null, roll.rollId + "_" + index);
            roll.frames.add(frame);
            roll.currentCount++;
            if (roll.currentCount >= roll.size) {
                roll.status = STATUS_READY_TO_DEVELOP;
            }
            saveLocked(ctx);
            return frame;
        }
    }

    /** The roll's display name: film + size + date. FilmPresets.byFilm
     *  falls back to Portra 400 for any stock it does not know, so a
     *  Fotufilm roll used to be named "Portra 400" while its film line
     *  said Agfachrome -- the name must resolve the film for either
     *  engine, like the activities' filmDisplayName does. */
    private static String rollName(Context ctx, String filmStock, int size, long createdAt) {
        final String film;
        if (app.spektralab.engine.FotuFilm.isFotu(filmStock)) {
            final String id = app.spektralab.engine.FotuFilm.idOf(filmStock);
            String name = id;
            try {
                final java.util.List<app.spektralab.engine.FotuFilm.Stock> catalog =
                        app.spektralab.engine.FotuFilm.readCatalog(ctx);
                for (app.spektralab.engine.FotuFilm.Stock s : catalog) {
                    if (s.id.equals(id)) {
                        name = s.name;
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
            film = name;
        } else {
            film = FilmPresets.byFilm(filmStock).displayName;
        }
        return film + " · " + size + "张 · "
                + new SimpleDateFormat("MM-dd", Locale.US).format(new Date(createdAt));
    }

    /** Change the film of a roll that has not started developing. */
    public static void setRollFilm(Context ctx, String rollId, String filmStock, String printStock)
            throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            final FilmRoll roll = getRollLocked(rollId);
            if (roll == null) throw new IllegalStateException("胶卷不存在。");
            if (STATUS_DEVELOPING.equals(roll.status) || STATUS_DEVELOPED.equals(roll.status)) {
                throw new IllegalStateException("冲洗开始后不能换胶片。");
            }
            roll.filmStock = filmStock;
            roll.printStock = printStock;
            roll.name = rollName(ctx, filmStock, roll.size, roll.createdAt);
            saveLocked(ctx);
        }
    }

    /** End the roll early (secondary confirmation is the UI's job). */
    public static void cutRoll(Context ctx, String rollId) throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            final FilmRoll roll = getRollLocked(rollId);
            if (roll == null) throw new IllegalStateException("胶卷不存在。");
            if (!STATUS_SHOOTING.equals(roll.status)) {
                throw new IllegalStateException("本卷不在拍摄中。");
            }
            if (roll.currentCount == 0) {
                throw new IllegalStateException("本卷还没拍，不能剪片。");
            }
            roll.status = STATUS_READY_TO_DEVELOP;
            saveLocked(ctx);
        }
    }

    /** Drop a roll that has no shots (change film/size before shooting). */
    public static void abandonEmptyRoll(Context ctx, String rollId) throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            final FilmRoll roll = getRollLocked(rollId);
            if (roll == null) return;
            if (roll.currentCount != 0) {
                throw new IllegalStateException("本卷已有照片，不能丢弃。");
            }
            rolls.remove(roll);
            saveLocked(ctx);
        }
    }

    public static void setRollStatus(Context ctx, String rollId, String status) throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            final FilmRoll roll = getRollLocked(rollId);
            if (roll == null) throw new IllegalStateException("胶卷不存在。");
            // S-21: the roll is a state machine -- a blind assignment let
            // a caller jump SHOOTING straight to DEVELOPED (or revive a
            // DEVELOPED roll into DEVELOPING) with no error. The direct
            // assignments in cutRoll / cancelDevelop / redevelop keep
            // their own guards; this is the shared gate for the
            // service path.
            if (!roll.status.equals(status) && !isLegalRollTransition(roll.status, status)) {
                throw new IllegalStateException("胶卷状态不能从 " + roll.status + " 变为 " + status + "。");
            }
            roll.status = status;
            saveLocked(ctx);
        }
    }

    /** Legal roll transitions: shooting finishes to ready, ready
     *  develops, developing finishes or cancels back to ready,
     *  developed re-develops via ready. */
    private static boolean isLegalRollTransition(String from, String to) {
        if (STATUS_SHOOTING.equals(from)) return STATUS_READY_TO_DEVELOP.equals(to);
        if (STATUS_READY_TO_DEVELOP.equals(from)) return STATUS_DEVELOPING.equals(to);
        if (STATUS_DEVELOPING.equals(from)) {
            return STATUS_DEVELOPED.equals(to) || STATUS_READY_TO_DEVELOP.equals(to);
        }
        if (STATUS_DEVELOPED.equals(from)) return STATUS_READY_TO_DEVELOP.equals(to);
        return false;
    }

    public static void setDevelopEndsAt(Context ctx, String rollId, long endsAt) throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            final FilmRoll roll = getRollLocked(rollId);
            if (roll == null) throw new IllegalStateException("胶卷不存在。");
            roll.developEndsAt = endsAt;
            saveLocked(ctx);
        }
    }

    public static void setDevelopTotalMs(Context ctx, String rollId, long totalMs) throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            final FilmRoll roll = getRollLocked(rollId);
            if (roll == null) throw new IllegalStateException("胶卷不存在。");
            roll.developTotalMs = totalMs;
            saveLocked(ctx);
        }
    }

    public static void setDevelopDone(Context ctx, String rollId, boolean done) throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            final FilmRoll roll = getRollLocked(rollId);
            if (roll == null) throw new IllegalStateException("胶卷不存在。");
            roll.developDone = done;
            saveLocked(ctx);
        }
    }

    /** Phase 6 (D2): record the conditions a develop run started with,
     *  once, on a fresh start. Called only from DarkroomActivity
     *  .startDevelop when the roll is READY_TO_DEVELOP; a resume
     *  (DEVELOPING) never calls it, so the snapshot keeps the first
     *  run's conditions. */
    public static void setDevelopSnapshot(Context ctx, String rollId, float devTempC,
                                          String weatherCondition, float weatherTempC,
                                          String weatherPeriod) throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            final FilmRoll roll = getRollLocked(rollId);
            if (roll == null) throw new IllegalStateException("胶卷不存在。");
            roll.devTempC = devTempC;
            roll.weatherCondition = weatherCondition;
            roll.weatherTempC = weatherTempC;
            roll.weatherPeriod = weatherPeriod;
            saveLocked(ctx);
        }
    }

    /** Phase 4 (weather-develop): mark a DEVELOPED roll confirmed
     *  ("确认出片"). Confirmation is a flag, not a new status: the roll
     *  stays DEVELOPED, its frames stay finished, and its originals are
     *  NOT deleted -- the negatives stay in the private roll directory,
     *  so a confirmed roll can still be re-developed later. */
    public static void setDevelopConfirmed(Context ctx, String rollId, boolean confirmed)
            throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            final FilmRoll roll = getRollLocked(rollId);
            if (roll == null) throw new IllegalStateException("胶卷不存在。");
            if (!STATUS_DEVELOPED.equals(roll.status)) {
                throw new IllegalStateException("本卷还没出片，不能确认。");
            }
            roll.developConfirmed = confirmed;
            saveLocked(ctx);
        }
    }

    /** Phase 4 (weather-develop): cancel a DEVELOPING roll back to
     *  "待冲洗" (READY_TO_DEVELOP). The countdown state is cleared, so
     *  the next run starts a fresh countdown; frames already scanned
     *  keep their finishedUri, so the next run skips them instead of
     *  re-rendering. Originals are untouched. */
    public static void cancelDevelop(Context ctx, String rollId) throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            final FilmRoll roll = getRollLocked(rollId);
            if (roll == null) throw new IllegalStateException("胶卷不存在。");
            if (!STATUS_DEVELOPING.equals(roll.status)) {
                throw new IllegalStateException("本卷不在冲洗中。");
            }
            roll.status = STATUS_READY_TO_DEVELOP;
            roll.developEndsAt = 0;
            roll.developTotalMs = 0;
            roll.developDone = false;
            saveLocked(ctx);
        }
    }

    /** Phase 4 (weather-develop): send a DEVELOPED roll back to
     *  "待冲洗" for a re-wash at a different temperature or paper.
     *  Every frame's finishedUri is cleared, so the next run re-renders
     *  the whole roll from the originals; the originals themselves are
     *  untouched, and already-exported album files are left alone (the
     *  re-wash writes fresh copies). */
    public static void resetForRedevelop(Context ctx, String rollId) throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            final FilmRoll roll = getRollLocked(rollId);
            if (roll == null) throw new IllegalStateException("胶卷不存在。");
            if (!STATUS_DEVELOPED.equals(roll.status)) {
                throw new IllegalStateException("本卷还没出片，不能重冲。");
            }
            // Negatives manager: a frame whose original is gone cannot be
            // rendered again, so a roll with any cleared original cannot
            // be re-developed as a whole. Check before mutating anything.
            for (ShotFrame f : roll.frames) {
                if (f.originalCleared) {
                    throw new IllegalStateException("这卷有底片已被清理，不能重新冲洗。");
                }
            }
            roll.status = STATUS_READY_TO_DEVELOP;
            roll.developEndsAt = 0;
            roll.developTotalMs = 0;
            roll.developDone = false;
            roll.developConfirmed = false;
            for (ShotFrame f : roll.frames) f.finishedUri = null;
            saveLocked(ctx);
        }
    }

    // ------------------------------------------------------------------
    // Negatives manager: preview and clean up latent originals.
    // ------------------------------------------------------------------

    /** Human-readable byte count ("312 MB", "1.2 GB") for the UI. */
    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) {
            return String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0);
        }
        if (bytes < 1024L * 1024 * 1024) {
            return String.format(java.util.Locale.US, "%.1f MB",
                    bytes / (1024.0 * 1024));
        }
        return String.format(java.util.Locale.US, "%.2f GB",
                bytes / (1024.0 * 1024 * 1024));
    }

    /** Bytes of latent originals a roll still holds. Cleared frames and
     *  missing files count 0. Only file metadata is read, never pixels. */
    public static long rollOriginalsBytes(Context ctx, String rollId) throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            final FilmRoll roll = getRollLocked(rollId);
            if (roll == null) return 0;
            long total = 0;
            for (ShotFrame f : roll.frames) {
                if (f.originalCleared) continue;
                if (f.originalPath == null || f.originalPath.isEmpty()) continue;
                final File file = new File(f.originalPath);
                if (file.exists()) total += file.length();
            }
            return total;
        }
    }

    /** Result of clearing originals: frames cleared, bytes freed, failures. */
    public static final class ClearResult {
        public final int cleared;
        public final long freedBytes;
        public final int failed;

        public ClearResult(int cleared, long freedBytes, int failed) {
            this.cleared = cleared;
            this.freedBytes = freedBytes;
            this.failed = failed;
        }
    }

    /** Delete the latent originals of the given frames of a DEVELOPED roll.
     *  Only frames that already have a finished photo may be cleared --
     *  an undeveloped frame's original IS the photo, and deleting it
     *  would lose it. The finished photos in the album are untouched;
     *  cleared frames can no longer be re-developed (see
     *  resetForRedevelop). Callers pass frame indexes, not ids. A file
     *  that is already gone still counts as cleared; a file that refuses
     *  to delete counts as failed and stays marked. */
    public static ClearResult clearFrameOriginals(Context ctx, String rollId,
            java.util.Set<Integer> frameIndexes) throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            final FilmRoll roll = getRollLocked(rollId);
            if (roll == null) throw new IllegalStateException("胶卷不存在。");
            if (!STATUS_DEVELOPED.equals(roll.status)) {
                throw new IllegalStateException("这卷还没出片，不能清理底片。");
            }
            int cleared = 0;
            long freed = 0;
            int failed = 0;
            for (ShotFrame f : roll.frames) {
                if (!frameIndexes.contains(f.frameIndex)) continue;
                if (f.originalCleared) continue;
                if (f.finishedUri == null) {
                    failed++;
                    continue;
                }
                final File file = (f.originalPath == null || f.originalPath.isEmpty())
                        ? null : new File(f.originalPath);
                if (file == null || !file.exists()) {
                    f.originalCleared = true;
                    cleared++;
                    continue;
                }
                final long size = file.length();
                if (file.delete()) {
                    f.originalCleared = true;
                    cleared++;
                    freed += size;
                } else {
                    failed++;
                }
            }
            saveLocked(ctx);
            return new ClearResult(cleared, freed, failed);
        }
    }

    /** Record one scanned frame's finished photo (album Uri). */
    public static void setFrameFinished(Context ctx, String rollId, int frameIndex, String finishedUri)
            throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            final FilmRoll roll = getRollLocked(rollId);
            if (roll == null) throw new IllegalStateException("胶卷不存在。");
            for (ShotFrame f : roll.frames) {
                if (f.frameIndex == frameIndex) {
                    f.finishedUri = finishedUri;
                    f.failedReason = null;
                    saveLocked(ctx);
                    return;
                }
            }
            throw new IllegalStateException("第 " + frameIndex + " 张底片不存在。");
        }
    }

    /** Record one frame's scan failure (S-17). The frame keeps its
     *  finishedUri null, so a re-develop retries it; the reason is
     *  kept so the darkroom can say why it failed instead of
     *  leaving the roll stuck in DEVELOPING. */
    public static void setFrameFailed(Context ctx, String rollId, int frameIndex, String reason)
            throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            final FilmRoll roll = getRollLocked(rollId);
            if (roll == null) throw new IllegalStateException("胶卷不存在。");
            for (ShotFrame f : roll.frames) {
                if (f.frameIndex == frameIndex) {
                    f.failedReason = reason;
                    saveLocked(ctx);
                    return;
                }
            }
            throw new IllegalStateException("第 " + frameIndex + " 张底片不存在。");
        }
    }

    /**
     * Cycle the film to the next preset. If a roll is shooting (or waiting
     * to develop) the roll's film changes with it -- the film is a
     * render-time parameter, so this is safe until developing starts. The
     * preference is kept in sync so the next roll starts on the same film.
     */
    public static FilmPresets.Preset cycleFilmPreset(Context ctx) throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            FilmRoll active = null;
            for (FilmRoll r : rolls) {
                if (isActive(r.status)) {
                    active = r;
                    break;
                }
            }
            final String effective = (active != null
                    && (STATUS_SHOOTING.equals(active.status)
                    || STATUS_READY_TO_DEVELOP.equals(active.status)))
                    ? active.filmStock : getFilmPreset(ctx);
            final FilmPresets.Preset next = FilmPresets.nextAfter(effective);
            if (active != null
                    && (STATUS_SHOOTING.equals(active.status)
                    || STATUS_READY_TO_DEVELOP.equals(active.status))) {
                setRollFilm(ctx, active.rollId, next.filmStock, next.printStock);
            }
            setFilmPreset(ctx, next.filmStock);
            return next;
        }
    }

    /** Detail pass: the Fotufilm counterpart of cycleFilmPreset. Cycles the
     *  catalog the caller read (FotuFilm.readCatalog) and returns the new
     *  stock id with its "fotu:" prefix. Like cycleFilmPreset it updates
     *  the active roll's film while shooting/ready (keeping the roll's
     *  paper -- the Fotufilm render path ignores printStock and uses the
     *  stock's default medium), and always the shared fotu preset. The
     *  fallback is the catalog's first stock, used until the user first
     *  picks a Fotufilm stock. */
    public static String cycleFotuFilmPreset(Context ctx,
                                             java.util.List<app.spektralab.engine.FotuFilm.Stock> catalog,
                                             String fallback) throws IOException {
        ensureLoaded(ctx);
        synchronized (LOCK) {
            FilmRoll active = null;
            for (FilmRoll r : rolls) {
                if (isActive(r.status)) {
                    active = r;
                    break;
                }
            }
            final boolean rollIsFotu = active != null
                    && (STATUS_SHOOTING.equals(active.status)
                    || STATUS_READY_TO_DEVELOP.equals(active.status))
                    && app.spektralab.engine.FotuFilm.isFotu(active.filmStock);
            final String effective = rollIsFotu ? active.filmStock
                    : (getFotuFilmPreset(ctx) != null ? getFotuFilmPreset(ctx) : fallback);
            String next = fallback;
            if (catalog != null && !catalog.isEmpty()) {
                int at = -1;
                for (int i = 0; i < catalog.size(); i++) {
                    if ((app.spektralab.engine.FotuFilm.PREFIX + catalog.get(i).id)
                            .equals(effective)) {
                        at = i;
                        break;
                    }
                }
                next = app.spektralab.engine.FotuFilm.PREFIX
                        + catalog.get((at + 1) % catalog.size()).id;
            }
            if (active != null
                    && (STATUS_SHOOTING.equals(active.status)
                    || STATUS_READY_TO_DEVELOP.equals(active.status))) {
                setRollFilm(ctx, active.rollId, next, active.printStock);
            }
            setFotuFilmPreset(ctx, next);
            return next;
        }
    }
}
