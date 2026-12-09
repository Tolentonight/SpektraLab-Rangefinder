package app.spektralab;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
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
import android.util.Size;
import android.util.SparseIntArray;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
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
    private Button shutterButton;

    /** Phase 2: realistic mode -- the film switcher, the roll button, the cut button. */
    private Button filmButton;
    private Button rollButton;
    private Button cutButton;
    private boolean realisticMode = false;
    private volatile FilmRollStore.FilmRoll currentRoll;
    private volatile File captureTarget;
    private String selectedFilm;
    private String selectedPaper;
    private MediaActionSound shutterSound;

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
        buildUi();
        // Phase 2: the mode switch (MainActivity's "拟真" pill) and the
        // film the next immediate render -- or the next roll -- starts on.
        realisticMode = FilmRollStore.isRealisticMode(this);
        selectedFilm = FilmRollStore.getFilmPreset(this);
        selectedPaper = FilmPresets.byFilm(selectedFilm).printStock;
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
        if (permissionGranted && !rendering && cameraDevice == null) {
            startCameraWhenReady();
        }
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

    private void buildUi() {
        final FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        // Phase 2: the view sizes itself to the preview buffer's aspect
        // ratio and centres itself -- no more forced-fullscreen stretch.
        // (The Phase 1 transform matrix is gone: it did nothing in
        // portrait, which is why build #20 still looked squashed.)
        previewView = new AutoFitTextureView(this);
        previewView.setLayoutParams(new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        root.addView(previewView);

        final Button close = new Button(this);
        close.setText("关闭");
        close.setOnClickListener(v -> finish());
        final FrameLayout.LayoutParams closeLp = new FrameLayout.LayoutParams(
                -2, -2, Gravity.TOP | Gravity.END);
        closeLp.topMargin = dp(16);
        closeLp.rightMargin = dp(16);
        root.addView(close, closeLp);

        final LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setGravity(Gravity.CENTER_HORIZONTAL);
        final FrameLayout.LayoutParams bottomLp = new FrameLayout.LayoutParams(
                -1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        bottomLp.bottomMargin = dp(32);
        // Phase 2: film switcher, roll page, early cut -- above the status line.
        final LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_HORIZONTAL);
        filmButton = new Button(this);
        filmButton.setText("Portra 400");
        filmButton.setOnClickListener(v -> cycleFilm());
        topRow.addView(filmButton, rowBtnLp());
        rollButton = new Button(this);
        rollButton.setText("胶卷");
        rollButton.setOnClickListener(v ->
                startActivity(new Intent(this, FilmRollActivity.class)));
        topRow.addView(rollButton, rowBtnLp());
        cutButton = new Button(this);
        cutButton.setText("剪片");
        cutButton.setVisibility(View.GONE);
        cutButton.setOnClickListener(v -> confirmCut());
        topRow.addView(cutButton, rowBtnLp());
        bottom.addView(topRow, new LinearLayout.LayoutParams(-1, -2));
        statusText = new TextView(this);
        statusText.setText("取景中");
        statusText.setTextColor(0xFFFFFFFF);
        statusText.setTextSize(14);
        statusText.setGravity(Gravity.CENTER);
        bottom.addView(statusText, new LinearLayout.LayoutParams(-1, -2));
        shutterButton = new Button(this);
        shutterButton.setText("拍照");
        shutterButton.setOnClickListener(v -> takePicture());
        final LinearLayout.LayoutParams shutterLp =
                new LinearLayout.LayoutParams(dp(160), dp(56));
        shutterLp.topMargin = dp(12);
        bottom.addView(shutterButton, shutterLp);
        root.addView(bottom, bottomLp);
        setContentView(root);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private LinearLayout.LayoutParams rowBtnLp() {
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(dp(4), 0, dp(4), 0);
        return lp;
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
    private void refreshRollUi() {
        if (filmButton == null || rollButton == null || cutButton == null) return;
        if (!realisticMode) {
            filmButton.setText(FilmPresets.byFilm(selectedFilm).displayName);
            rollButton.setText("胶卷");
            cutButton.setVisibility(View.GONE);
            if (!rendering) shutterButton.setEnabled(true);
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
            filmButton.setText(FilmPresets.byFilm(selectedFilm).displayName);
            rollButton.setText("装卷");
            cutButton.setVisibility(View.GONE);
            shutterButton.setEnabled(false);
            if (!rendering) setStatus("没有胶卷，去胶卷页装一卷。");
            return;
        }
        filmButton.setText(FilmPresets.byFilm(currentRoll.filmStock).displayName);
        if (FilmRollStore.STATUS_SHOOTING.equals(currentRoll.status)) {
            rollButton.setText("胶卷 " + currentRoll.currentCount + "/" + currentRoll.size);
            cutButton.setVisibility(currentRoll.currentCount > 0 ? View.VISIBLE : View.GONE);
            if (!rendering) shutterButton.setEnabled(true);
            if (!rendering) {
                setStatus("已拍第 " + currentRoll.currentCount + "/" + currentRoll.size + " 张");
            }
        } else if (FilmRollStore.STATUS_READY_TO_DEVELOP.equals(currentRoll.status)) {
            rollButton.setText("待冲洗");
            cutButton.setVisibility(View.GONE);
            shutterButton.setEnabled(false);
            if (!rendering) setStatus("本卷已拍满，去胶卷页冲洗。");
        } else {
            rollButton.setText("冲洗中");
            cutButton.setVisibility(View.GONE);
            shutterButton.setEnabled(false);
            if (!rendering) setStatus("本卷正在冲洗，去胶卷页查看进度。");
        }
    }

    /** Phase 2: cycle the film preset (the roll's film until developing). */
    private void cycleFilm() {
        try {
            final FilmPresets.Preset next = FilmRollStore.cycleFilmPreset(this);
            selectedFilm = next.filmStock;
            selectedPaper = next.printStock;
            Toast.makeText(getApplicationContext(), "胶片：" + next.displayName,
                    Toast.LENGTH_SHORT).show();
            refreshRollUi();
        } catch (Throwable t) {
            Toast.makeText(getApplicationContext(), "换片失败：" + t.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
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
        startCameraThread();
        try {
            final CameraManager manager =
                    (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            final String[] ids = manager.getCameraIdList();
            String firstId = null;
            String mainId = null;
            int mainNum = Integer.MAX_VALUE;
            for (String id : ids) {
                if (firstId == null) firstId = id;
                final CameraCharacteristics c = manager.getCameraCharacteristics(id);
                final Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing == null
                        || facing != CameraCharacteristics.LENS_FACING_BACK) continue;
                // Primary rear camera, by the platform's own definition
                // (Android CDD 2.2.7.2 [7.5/H-1-1], Android 11/12/13):
                // "The primary rear-facing camera is the rear-facing
                // camera with the lowest camera ID." Lowest ID wins, not
                // largest sensor and not list luck. Sensor size is the
                // wrong key: a telephoto can out-size the main on some
                // phones, and a logical multi-camera (which the CDD
                // requires for the primary rear when there is more than
                // one rear RGB camera, [7.5/H-1-13]) may report no sensor
                // size at all -- ranking by size would skip it and open a
                // physical sub-camera directly. Open the logical camera
                // as-is; the system exposes its wide (main) physical
                // camera by default. Camera IDs are normally numeric
                // ("0", "1", ...); a non-numeric id keeps list order
                // (first rear found wins).
                final int num = parseCameraId(id);
                if (mainId == null || num < mainNum) {
                    mainId = id;
                    mainNum = num;
                }
            }
            final String cameraId = mainId != null ? mainId : firstId;
            if (cameraId == null) {
                showErrorAndFinish("这台设备没有摄像头。");
                return;
            }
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
            }
            final Surface previewSurface = new Surface(texture);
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
            final CaptureRequest.Builder builder = cameraDevice.createCaptureRequest(
                    CameraDevice.TEMPLATE_PREVIEW);
            builder.addTarget(previewSurface);
            builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
            final int af = continuousPictureAfMode();
            if (af >= 0) builder.set(CaptureRequest.CONTROL_AF_MODE, af);
            captureSession.setRepeatingRequest(builder.build(), null, cameraHandler);
        } catch (CameraAccessException e) {
            showErrorAndFinish("相机预览启动失败：" + e.getMessage());
        }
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
            builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
            final int af = continuousPictureAfMode();
            if (af >= 0) builder.set(CaptureRequest.CONTROL_AF_MODE, af);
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
