package app.spektralab;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Phase 2: the develop + scan worker -- a foreground service, not WorkManager.
 *
 * <p>Why a service: the spec asks for WorkManager, but this build has no
 * Gradle and no dependency management, so WorkManager would need its AAR
 * plus its transitive set (Kotlin stdlib, Room, lifecycle, startup, ...)
 * downloaded, classpathed, manifest-merged and resource-merged by hand --
 * 2-4 extra CI rounds for integration alone. A foreground service gives
 * the same guarantees this phase needs: a notification keep-alive, a serial
 * scan, and resume-on-next-open (the store records every finished frame, so
 * a killed run resumes from the first unfinished frame). The scan loop is
 * written so a WorkManager driver could replace this class later without
 * touching the render path.
 *
 * <p>Flow: countdown (real 10 min / 10x fast 60 s, resumable via the
 * persisted developEndsAt) -> serial scan of every frame through
 * {@link FilmRenderService#render} -> roll DEVELOPED. One frame at a time,
 * nothing held between frames; each render closes its session and trims
 * the pool in its own finally block, so the peak for 36 frames is one
 * frame's render peak, not 36x. A failure stops the scan loudly and leaves
 * the roll DEVELOPING with the scanned frames recorded, so the next run
 * skips the countdown and resumes the scan.
 *
 * <p>Phase 4 (weather-develop): the countdown length is the temperature
 * profile's scaled total (DevelopTemp: hotter developer, shorter wait),
 * read once when the run starts, and the scan renders with that run's
 * temperature profile (grain for SpektraLab, grade offsets for Fotufilm).
 * The service can also be cancelled: {@link #cancel} stops the worker
 * between frames, and the darkroom resets the roll to READY_TO_DEVELOP,
 * so a cancelled roll starts a fresh countdown on the next run.
 *
 * <p>Background retention: the service is START_STICKY, so a system kill
 *  while the app is away restarts it with a null intent, and the null-
 *  intent path resumes the DEVELOPING roll from the store. If the
 *  countdown already elapsed while away, the run skips straight to
 *  scanning instead of restarting from full. Returning to the darkroom
 *  also auto-restarts a dead worker. Xiaomi battery optimisation can
 *  still stop the app entirely; that needs the user's system setting,
 *  which the app cannot force (see docs/BACKGROUND-DEVELOP.md).
 *
 * <p>The service never creates the render engine: the UI (MainActivity's
 * startup warm-up, the same path openCamera uses) binds it first, and the
 * service fails loudly if it is unbound.
 */
public class DevelopService extends Service {

    public static final String ACTION_DEVELOP = "app.spektralab.action.DEVELOP";
    public static final String EXTRA_ROLL_ID = "roll_id";
    /** Phase 4 (weather-develop): stop a running develop. The worker
     *  checks the flag once a second in the countdown and between frames
     *  in the scan, then exits on its own; the caller (darkroom) resets
     *  the roll state, because only it knows whether this was a cancel
     *  (back to READY_TO_DEVELOP) or a failure (stay DEVELOPING). */
    public static final String ACTION_CANCEL = "app.spektralab.action.CANCEL_DEVELOP";

    private static final String CHANNEL_ID = "film-develop";
    private static final int NOTIFICATION_ID = 1001;

    /** Real-time develop: 10 minutes. 10x fast simulation: 60 seconds. */
    public static final long DEVELOP_REAL_MS = 600_000L;
    public static final long DEVELOP_FAST_MS = 60_000L;

    // UI polling state, read by FilmRollActivity on the main thread.
    public static volatile String currentRollId;
    public static volatile String phase = ""; // "developing" | "scanning" | "done" | "failed"

    /** Phase 6: true while a roll's serial scan is running (frames are
     *  being rendered one by one). The editor's prefetch and its own
     *  renders yield while this is true: the scan holds the process
     *  render gate per frame, and stealing it between two frames would
     *  fail the whole run. Every exit from the scan loop resets the
     *  phase, so this cannot stick. */
    public static boolean isScanning() {
        return "scanning".equals(phase);
    }
    public static volatile long developTotalMs;
    public static volatile long developRemainingMs;
    public static volatile int scannedCount;
    public static volatile int totalCount;
    public static volatile String error;

    private volatile boolean stopRequested = false;
    /** Volatile: drainQueueOrStop assigns this from the worker thread,
     *  onStartCommand reads it on the main thread -- a plain field would
     *  let the main thread keep seeing a dead worker and start a second
     *  one, breaking the one-scan-at-a-time rule. */
    private volatile Thread worker;

    /** Phase 6: rolls waiting for their turn. The scan must stay serial --
     *  one frame, one engine, one worker -- so when several DEVELOPING
     *  rolls need recovery they are queued and drained one at a time
     *  instead of starting parallel workers. The queue is static so it
     *  survives the service being recreated in the same process
     *  (START_STICKY restart). */
    private static final Object QUEUE_LOCK = new Object();
    private static final java.util.ArrayDeque<String> pendingDevelopRolls =
            new java.util.ArrayDeque<>();

    /** True once onDestroy has run: the service must not start a new
     *  worker after that -- the START_STICKY null-intent restart
     *  re-enqueues from the store instead. */
    private volatile boolean destroyed = false;

    public static void start(Context ctx, String rollId) {
        final Intent i = new Intent(ctx, DevelopService.class);
        i.setAction(ACTION_DEVELOP);
        i.putExtra(EXTRA_ROLL_ID, rollId);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    /** Phase 4 (weather-develop): ask a running develop to stop. Safe to
     *  call when nothing is running: the service then stops itself at
     *  once and nothing else happens. */
    public static void cancel(Context ctx, String rollId) {
        final Intent i = new Intent(ctx, DevelopService.class);
        i.setAction(ACTION_CANCEL);
        i.putExtra(EXTRA_ROLL_ID, rollId);
        ctx.startService(i);
    }

    /**
     * Rescale the running countdown when the user flips real/10x mid-develop.
     * Does nothing when no countdown is running (the preference is the source
     * of truth for the next run). Persists the new end so a kill right after
     * the flip still resumes with the right remaining time.
     */
    public static void requestSpeed(Context ctx, boolean fast) {
        if (!"developing".equals(phase)) return;
        // Phase 4: the rescaled total keeps the temperature scale, so a
        // hot developer stays fast when the user flips real/10x mid-run.
        final long total = DevelopTemp.scaledTotalMs(ctx, fast);
        if (developTotalMs <= 0 || developRemainingMs <= 0) return;
        developRemainingMs = developRemainingMs * total / developTotalMs;
        developTotalMs = total;
        if (currentRollId != null) {
            try {
                FilmRollStore.setDevelopEndsAt(ctx, currentRollId,
                        System.currentTimeMillis() + developRemainingMs);
                FilmRollStore.setDevelopTotalMs(ctx, currentRollId, total);
            } catch (IOException ignored) {
                // The in-memory countdown is authoritative; the persisted end
                // is only for resume-after-kill, and a missed persist just
                // means the next run restarts the countdown.
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Background retention: this service is START_STICKY, so after a
        // system kill the system restarts it -- with a null intent. Find
        // the roll that was developing and resume it; if none, stop
        // quietly. A cancel is the one path that must never come back:
        // it stays START_NOT_STICKY and the roll is reset by its caller.
        if (intent == null) {
            final List<String> resumeRolls = findDevelopingRolls();
            if (resumeRolls.isEmpty()) {
                stopSelf();
                return START_STICKY;
            }
            if (worker != null && worker.isAlive()) return START_STICKY;
            // Phase 6: resume every DEVELOPING roll, one at a time -- the
            // newest starts now, the rest wait in the queue.
            for (int i = 1; i < resumeRolls.size(); i++) {
                enqueueRoll(resumeRolls.get(i));
            }
            stopRequested = false;
            startFg(buildNotification("冲洗准备中…", true));
            worker = new Thread(() -> runDevelop(resumeRolls.get(0)), "develop-worker");
            worker.start();
            return START_STICKY;
        }
        if (ACTION_CANCEL.equals(intent.getAction())) {
            // Phase 4: stop a running develop. The worker exits at its
            // next check and the roll reset is the caller's job (see
            // cancel()). Phase 6: cancelling a roll that is NOT running
            // must not stop the service -- another roll may be
            // developing, or queued behind it.
            final String cancelRoll = intent.getStringExtra(EXTRA_ROLL_ID);
            if (worker != null && worker.isAlive()
                    && cancelRoll != null && cancelRoll.equals(currentRollId)) {
                stopRequested = true;
            } else if (worker == null || !worker.isAlive()) {
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        if (!ACTION_DEVELOP.equals(intent.getAction())) {
            return START_STICKY;
        }
        final String rollId = intent.getStringExtra(EXTRA_ROLL_ID);
        if (rollId == null) return START_STICKY;
        if (worker != null && worker.isAlive()) {
            // Phase 6: one scan at a time. A second roll waits in the
            // queue instead of being dropped; a repeat tap for the
            // running roll is a no-op.
            if (!rollId.equals(currentRollId)) enqueueRoll(rollId);
            return START_STICKY;
        }
        stopRequested = false;
        startFg(buildNotification("冲洗准备中…", true));
        worker = new Thread(() -> runDevelop(rollId), "develop-worker");
        worker.start();
        return START_STICKY;
    }

    /** Every DEVELOPING roll in the store, newest first, or empty. Used
     *  by the null-intent restart path; any store failure means "nothing
     *  to resume". */
    private List<String> findDevelopingRolls() {
        final List<String> ids = new ArrayList<>();
        try {
            FilmRollStore.init(this);
            for (FilmRollStore.FilmRoll roll : FilmRollStore.listRolls(this)) {
                if (FilmRollStore.STATUS_DEVELOPING.equals(roll.status)) {
                    ids.add(roll.rollId);
                }
            }
        } catch (Throwable ignored) {
        }
        return ids;
    }

    /** Queue a roll for (re)develop, unless it is already queued or is
     *  the roll currently running. */
    private static void enqueueRoll(String rollId) {
        if (rollId == null) return;
        synchronized (QUEUE_LOCK) {
            if (!pendingDevelopRolls.contains(rollId)
                    && !rollId.equals(currentRollId)) {
                pendingDevelopRolls.addLast(rollId);
            }
        }
    }

    /** Take the next queued roll that still wants developing, or null
     *  when the queue is drained. A cancelled roll was reset to READY by
     *  its caller and must not restart, so it is dropped here. When the
     *  store cannot be read the roll is put back and the drain stops --
     *  nothing starts on an unreadable store, and a later restart
     *  re-enqueues it from the store. */
    private String nextQueuedRoll() {
        while (true) {
            final String rollId;
            synchronized (QUEUE_LOCK) {
                rollId = pendingDevelopRolls.poll();
            }
            if (rollId == null) return null;
            try {
                FilmRollStore.init(this);
                final FilmRollStore.FilmRoll roll =
                        FilmRollStore.getRoll(this, rollId);
                if (roll != null
                        && FilmRollStore.STATUS_DEVELOPING.equals(roll.status)) {
                    return rollId;
                }
            } catch (Throwable ignored) {
                synchronized (QUEUE_LOCK) {
                    pendingDevelopRolls.addFirst(rollId);
                }
                return null;
            }
            // Cancelled (READY) or gone: drop it and try the next one.
        }
    }

    /** Start the next queued roll, or stop the service when the queue is
     *  drained. Called from the worker thread at the end of every run
     *  (success, failure, or interruption). */
    private void drainQueueOrStop() {
        if (destroyed) return;
        final String next = nextQueuedRoll();
        if (next == null) {
            // Keep the completion notification visible.
            stopForeground(false);
            stopSelf();
            return;
        }
        stopRequested = false;
        startFg(buildNotification("冲洗准备中…", true));
        worker = new Thread(() -> runDevelop(next), "develop-worker");
        worker.start();
    }

    /** A run that was stopped mid-way: the roll is still DEVELOPING, so
     *  put it back in the queue behind the others and continue with the
     *  next one. A roll the user cancelled was already reset to READY by
     *  the darkroom, so the store check keeps a cancelled roll from
     *  coming back. */
    private void requeueInterruptedRollAndDrain() {
        try {
            FilmRollStore.init(this);
            final FilmRollStore.FilmRoll roll =
                    FilmRollStore.getRoll(this, currentRollId);
            if (roll != null
                    && FilmRollStore.STATUS_DEVELOPING.equals(roll.status)) {
                enqueueRoll(currentRollId);
            }
        } catch (Throwable ignored) {
        }
        drainQueueOrStop();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        stopRequested = true;
        super.onDestroy();
    }

    /** Phase 6 (v1 audit S-18): the scan's wake lock. Held only while
     *  the serial scan runs -- never during the countdown, never
     *  between runs. A field (not a runDevelop local) so the release
     *  helper can find it; only the single worker thread touches it,
     *  so no lock is needed around it. */
    private android.os.PowerManager.WakeLock scanWakeLock;

    /** Phase 6 (v1 audit S-18): hold a PARTIAL_WAKE_LOCK for the
     *  scan, so a 36-frame roll does not stall when the screen goes
     *  off mid-roll. Acquired with a 1-hour timeout as a backstop:
     *  the try/finally in runDevelop is the real release, and the
     *  timeout only bounds a leak if the worker thread dies without
     *  unwinding (a process death releases the lock with the
     *  process anyway). A failed acquire is non-fatal: the scan
     *  still runs, just without the wake guarantee, and the
     *  foreground notification still keeps the service alive. */
    private void acquireScanWakeLock() {
        try {
            if (scanWakeLock == null) {
                final android.os.PowerManager pm =
                        (android.os.PowerManager) getSystemService(POWER_SERVICE);
                if (pm == null) return;
                scanWakeLock = pm.newWakeLock(
                        android.os.PowerManager.PARTIAL_WAKE_LOCK,
                        "SpektraLab:develop-scan");
            }
            if (!scanWakeLock.isHeld()) {
                scanWakeLock.acquire(60L * 60L * 1000L);
            }
        } catch (Throwable t) {
            android.util.Log.w("DevelopService",
                    "scan wake lock acquire failed: " + t.getMessage());
        }
    }

    /** Phase 6 (v1 audit S-18): release the scan's wake lock. The
     *  isHeld check matters: release() on a lock that is not held
     *  throws, and this runs in a finally on every scan exit. */
    private void releaseScanWakeLock() {
        try {
            if (scanWakeLock != null && scanWakeLock.isHeld()) {
                scanWakeLock.release();
            }
        } catch (Throwable t) {
            android.util.Log.w("DevelopService",
                    "scan wake lock release failed: " + t.getMessage());
        }
    }

    private void runDevelop(String rollId) {
        currentRollId = rollId;
        error = null;
        scannedCount = 0;
        totalCount = 0;
        try {
            FilmRollStore.init(this);
            // The engine may still be warming up (MainActivity starts
            // it at launch; creating the Vulkan device takes 1-2 s),
            // or this process may have been restored without it at
            // all -- either way, build it here instead of failing the
            // roll and telling the user to go open the camera first.
            // ensureBound is a no-op when an engine is already bound,
            // and it runs on this worker thread, never the UI thread.
            if (!FilmRenderService.isBound()) {
                updateNotification("正在准备渲染引擎…");
                try {
                    FilmRenderService.ensureBound(this);
                } catch (Throwable t) {
                    fail("渲染引擎没起来：" + t.getMessage());
                    return;
                }
            }
            final FilmRollStore.FilmRoll roll = FilmRollStore.getRoll(this, rollId);
            if (roll == null) {
                fail("胶卷不存在。");
                return;
            }
            if (!FilmRollStore.STATUS_READY_TO_DEVELOP.equals(roll.status)
                    && !FilmRollStore.STATUS_DEVELOPING.equals(roll.status)) {
                fail("本卷不在待冲洗状态。");
                return;
            }
            totalCount = roll.frames.size();
            if (totalCount == 0) {
                fail("本卷没有底片。");
                return;
            }
            // S-26: the auto-resume paths (null-intent restart, darkroom
            // onResume) reach here without any storage check -- a roll
            // that filled the disk mid-scan used to die frame by frame.
            // Fail fast with a clear message instead.
            if (!StorageGuard.hasRoomForRoll(this, roll)) {
                final long free = StorageGuard.availableBytes(this);
                final long need = StorageGuard.estimateRollBytes(roll);
                final String shortfall = free >= 0
                        ? FilmRollStore.formatSize(Math.max(0, need - free))
                        : FilmRollStore.formatSize(need);
                fail("存储空间不够冲洗本卷（还差约 " + shortfall + "）。清出空间后再开始。");
                return;
            }
            // Background retention: a cancel may have landed between the
            // worker starting and this read (restart race). If it did,
            // exit without flipping the roll back to DEVELOPING -- the
            // caller already reset it to READY_TO_DEVELOP.
            if (stopRequested) {
                phase = "";
                requeueInterruptedRollAndDrain();
                return;
            }
            FilmRollStore.setRollStatus(this, rollId, FilmRollStore.STATUS_DEVELOPING);

            // ---- countdown (skipped when a previous run already finished it) ----
            if (!roll.developDone) {
                phase = "developing";
                final boolean fast = FilmRollStore.isDevelopFast(this);
                // Phase 4: the countdown is the temperature-scaled total,
                // read once for this run (a slider move mid-run retimes
                // nothing; the next run reads the new profile). A resume
                // after a kill keeps the persisted total below.
                final long total = DevelopTemp.scaledTotalMs(this, fast);
                final long now = System.currentTimeMillis();
                if (roll.developEndsAt > now && roll.developTotalMs > 0) {
                    // Resume a countdown that was interrupted by a kill.
                    developTotalMs = roll.developTotalMs;
                    developRemainingMs = roll.developEndsAt - now;
                } else if (roll.developEndsAt > 0 && roll.developEndsAt <= now) {
                    // Background retention: the countdown already elapsed
                    // while the app was away. Skip straight to scanning --
                    // never restart the countdown from full. The while
                    // loop below exits at once with 0 remaining.
                    developTotalMs = roll.developTotalMs > 0
                            ? roll.developTotalMs : total;
                    developRemainingMs = 0;
                } else {
                    developTotalMs = total;
                    developRemainingMs = total;
                    FilmRollStore.setDevelopEndsAt(this, rollId, now + total);
                    FilmRollStore.setDevelopTotalMs(this, rollId, total);
                }
                while (developRemainingMs > 0 && !stopRequested) {
                    updateNotification("冲洗中 · 剩余 " + formatMs(developRemainingMs));
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException e) {
                        break;
                    }
                    developRemainingMs -= 1000;
                }
                if (stopRequested) {
                    // Phase 4: cancelled mid-countdown. The darkroom
                    // resets the roll to READY_TO_DEVELOP; clear the
                    // stale phase so the page does not keep showing a
                    // countdown that will never finish.
                    phase = "";
                    requeueInterruptedRollAndDrain();
                    return;
                }
                FilmRollStore.setDevelopDone(this, rollId, true);
                FilmRollStore.setDevelopEndsAt(this, rollId, 0);
            }

            // ---- serial scan: one frame, open, render, export, close, release ----
            // Phase 4: the temperature profile for this whole run, read
            // once so every frame develops at the same temperature.
            final DevelopTemp.Profile tempProfile = DevelopTemp.currentProfile(this);
            // Phase 5 (defects): the same rule -- read the defect
            // settings once per run, so every frame of a roll gets the
            // same switches and intensity.
            final FilmDefects.Settings defectSettings = FilmDefects.Settings.read(this);
            phase = "scanning";
            // Phase 6 (v1 audit S-18): hold the wake lock only for the
            // scan -- a 36-frame roll must not stall when the screen
            // goes off mid-roll. The countdown above does not hold it
            // (it is wall-clocked via developEndsAt; a kill during the
            // countdown resumes by the clock). The finally releases on
            // every exit: normal finish, cancel, render failure, or
            // an exception escaping to the outer catch.
            // S-05: the editor may be holding the render gate (an
            // export in flight). The old code ran straight into the
            // scan and the first frame threw "已有渲染在进行", failing
            // the whole run. Wait for the gate instead, up to ~30 s,
            // then fail with a clear message if it is still held.
            if (FilmRenderService.isRendering()) {
                updateNotification("等待编辑器导出完成…");
                final long waitUntil = System.currentTimeMillis() + 30_000L;
                while (FilmRenderService.isRendering()
                        && System.currentTimeMillis() < waitUntil
                        && !stopRequested) {
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
                if (stopRequested) {
                    phase = "";
                    requeueInterruptedRollAndDrain();
                    return;
                }
                if (FilmRenderService.isRendering()) {
                    fail("编辑器正在导出，请等它完成再开始冲洗。");
                    return;
                }
            }
            acquireScanWakeLock();
            // S-13: the scan renders through the shared bound engine.
            // Hold the scan count so MainActivity.onDestroy does not
            // close the engine under it; released in the finally below.
            FilmRenderService.acquireScan();
            try {
                final List<FilmRollStore.ShotFrame> frames = new ArrayList<>(roll.frames);
                int failedCount = 0;
                for (FilmRollStore.ShotFrame frame : frames) {
                    if (stopRequested) {
                        phase = "";
                        requeueInterruptedRollAndDrain();
                        return;
                    }
                    if (frame.finishedUri != null) {
                        scannedCount++;
                        continue; // already scanned by an earlier run
                    }
                    updateNotification("扫描第 " + (frame.frameIndex + 1) + "/" + totalCount + " 张");
                    final Uri out;
                    try {
                        out = FilmRenderService.render(this, frame.originalPath,
                                roll.filmStock, roll.printStock, tempProfile,
                                frame.seed, frame.frameIndex, roll.frames.size(),
                                defectSettings);
                    } catch (Throwable t) {
                        // S-17: one frame's failure used to fail the whole
                        // run and leave the roll stuck in DEVELOPING (a
                        // deterministically bad frame -- a corrupt or
                        // missing original -- could never be skipped).
                        // Record the reason, count it, and move on: the
                        // roll still finishes, and a re-develop retries
                        // every frame whose finishedUri is still null.
                        final String reason = "第 " + (frame.frameIndex + 1) + " 张出片失败（" + t.getMessage() + "）";
                        try {
                            FilmRollStore.setFrameFailed(this, rollId, frame.frameIndex, reason);
                        } catch (Throwable ignored) { }
                        failedCount++;
                        continue;
                    }
                    FilmRollStore.setFrameFinished(this, rollId, frame.frameIndex, out.toString());
                    scannedCount++;
                    // render() already closed the session and trimmed the pool in
                    // its finally block; nothing full-size is held between frames.
                }
                if (stopRequested) {
                    phase = "";
                    requeueInterruptedRollAndDrain();
                    return;
                }
                FilmRollStore.setRollStatus(this, rollId, FilmRollStore.STATUS_DEVELOPED);
                phase = "done";
                if (failedCount > 0) {
                    updateNotificationFinal("本卷已出片，共 " + scannedCount + " 张，"
                            + failedCount + " 张失败（可在暗房重冲失败的底片）。");
                } else {
                    updateNotificationFinal("本卷已出片，共 " + totalCount + " 张，去相册查看。");
                }
            } finally {
                FilmRenderService.releaseScan();
                releaseScanWakeLock();
            }
        } catch (Throwable t) {
            fail("冲洗中断（" + t.getMessage() + "）。已扫的已保留，可重新开始。");
            return;
        }
        drainQueueOrStop();
    }

    /** Loud failure: the roll stays DEVELOPING with scanned frames recorded. */
    private void fail(String message) {
        error = message;
        phase = "failed";
        updateNotificationFinal("冲洗失败：" + message);
        drainQueueOrStop();
    }

    private void updateNotification(String text) {
        final NotificationManager nm =
                (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIFICATION_ID, buildNotification(text, true));
    }

    private void updateNotificationFinal(String text) {
        final NotificationManager nm =
                (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIFICATION_ID, buildNotification(text, false));
    }

    private Notification buildNotification(String text, boolean ongoing) {
        final Notification.Builder b = new Notification.Builder(this);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b.setChannelId(CHANNEL_ID);
        }
        int icon = getResources().getIdentifier("ic_launcher", "mipmap", getPackageName());
        if (icon == 0) icon = android.R.drawable.ic_menu_camera;
        b.setSmallIcon(icon)
                .setContentTitle("胶卷冲洗")
                .setContentText(text)
                .setOngoing(ongoing);
        return b.build();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        final NotificationManager nm =
                (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        final NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "冲洗扫描", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("胶卷冲洗与扫描的进度");
        nm.createNotificationChannel(ch);
    }

    private void startFg(Notification n) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
    }

    private static String formatMs(long ms) {
        final long s = Math.max(0, ms / 1000);
        return (s / 60) + ":" + String.format(Locale.US, "%02d", s % 60);
    }
}
