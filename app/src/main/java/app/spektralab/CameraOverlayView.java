package app.spektralab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/**
 * Phase 3: the viewfinder overlay -- guides and the level indicator.
 *
 * <p>Transparent, drawn over the live preview. Two optional aids, both
 * toggled from the camera settings panel:
 *
 * <ul>
 *   <li>Grid: thirds (3x3) or golden ratio (0.382 / 0.618) lines.</li>
 *   <li>Level: a horizontal line through the centre, rotated by the
 *       device's roll angle (from the accelerometer, smoothed), so it
 *       stays level with the horizon while the phone tilts. Within 1.5
 *       degrees of level it turns green and shows the angle.</li>
 * </ul>
 *
 * <p>The view never consumes touches (no onTouchEvent override, not
 * clickable), so the preview and the lens strip underneath keep theirs.
 */
public class CameraOverlayView extends View {

    public static final int GRID_OFF = 0;
    public static final int GRID_THIRDS = 1;
    public static final int GRID_GOLDEN = 2;

    private CameraSkin skin = CameraSkin.of(CameraSkin.Theme.HAZE,
            CameraSkin.Chassis.CAPSULE);

    private int gridMode = GRID_OFF;
    private boolean levelEnabled = false;
    /** Smoothed roll, in degrees (positive = tilted right). */
    private float rollDeg = 0f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public CameraOverlayView(Context context) {
        super(context);
        init();
    }

    public CameraOverlayView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        setBackgroundColor(0x00000000);
    }

    public void setSkin(CameraSkin skin) {
        if (skin != null) this.skin = skin;
        invalidate();
    }

    public void setGridMode(int gridMode) {
        this.gridMode = gridMode;
        invalidate();
    }

    public void setLevelEnabled(boolean levelEnabled) {
        this.levelEnabled = levelEnabled;
        invalidate();
    }

    /** Feed the roll angle (degrees). Low-passed here; redraws only when
     *  the smoothed value actually moved, so a 60 Hz sensor stream does
     *  not repaint the overlay 60 times a second for nothing.
     *  postInvalidate: the sensor callback may arrive off the UI thread. */
    public void setRoll(float deg) {
        final float next = rollDeg * 0.8f + deg * 0.2f;
        if (Math.abs(next - rollDeg) > 0.15f) {
            rollDeg = next;
            postInvalidate();
        } else {
            rollDeg = next;
        }
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        final int w = getWidth();
        final int h = getHeight();
        if (w <= 0 || h <= 0) return;

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));

        // --- grid ---
        if (gridMode != GRID_OFF) {
            paint.setColor(skin.gridLine);
            final float[] cuts = gridMode == GRID_GOLDEN
                    ? new float[]{0.382f, 0.618f}
                    : new float[]{1f / 3f, 2f / 3f};
            for (float c : cuts) {
                canvas.drawLine(w * c, 0, w * c, h, paint);
                canvas.drawLine(0, h * c, w, h * c, paint);
            }
        }

        // --- level line ---
        if (levelEnabled) {
            final boolean level = Math.abs(rollDeg) < 1.5f;
            paint.setColor(level ? skin.levelOk : skin.levelLine);
            paint.setStrokeWidth(dp(1.5f));
            final float cx = w / 2f;
            final float cy = h / 2f;
            final float half = w * 0.3f;
            canvas.save();
            canvas.rotate(-rollDeg, cx, cy);
            canvas.drawLine(cx - half, cy, cx + half, cy, paint);
            // Centre tick: the exact middle of the line.
            canvas.drawLine(cx, cy - dp(5), cx, cy + dp(5), paint);
            canvas.restore();
            if (level) {
                paint.setStyle(Paint.Style.FILL);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setTextSize(dp(11));
                canvas.drawText("水平", cx, cy + dp(22), paint);
                paint.setStyle(Paint.Style.STROKE);
            } else {
                paint.setStyle(Paint.Style.FILL);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setTextSize(dp(11));
                canvas.drawText(String.format(java.util.Locale.US, "%.1f°",
                        Math.abs(rollDeg)), cx, cy + dp(22), paint);
                paint.setStyle(Paint.Style.STROKE);
            }
        }
    }
}
