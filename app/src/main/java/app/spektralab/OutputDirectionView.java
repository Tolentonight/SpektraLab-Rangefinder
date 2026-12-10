package app.spektralab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Phase 6: the viewfinder's output-direction indicator -- a small
 * isosceles triangle (tip up) over one line of text, "照片输出方向".
 * It tells the user which way is up in the finished photo: the
 * triangle's tip always points at the finished photo's "up".
 *
 * <p>Driven by the same OrientationEventListener bucket as the capture
 * orientation (see CameraActivity.onDeviceOrientationChanged), so the
 * indicator and the finished photo can never disagree. The whole
 * compound rotates (clockwise degrees: 0 tip up, 90 tip right, 180
 * tip down, 270 tip left) with a short animation along the shortest
 * path, never a jump.
 *
 * <p>The triangle is drawn with a Canvas Path, never the ▲ character
 * -- font rendering of geometric shapes is unreliable across devices.
 * The view never consumes touches (not clickable), so taps pass
 * through to the viewfinder's tap-to-focus listener underneath.
 */
public class OutputDirectionView extends LinearLayout {

    /** The triangle: white, slightly transparent, with a fine dark
     *  stroke and a soft shadow so it reads on any preview scene. */
    private static final class TriangleView extends View {
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        TriangleView(Context context) {
            super(context);
            // The shadow layer only draws reliably in software mode;
            // this view is 16x12dp, so the software layer costs nothing.
            setLayerType(LAYER_TYPE_SOFTWARE, null);
            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(0xE6FFFFFF);
            fillPaint.setShadowLayer(dp(2), 0, dp(1), 0x66000000);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setColor(0x66000000);
            strokePaint.setStrokeWidth(dp(1));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            final float w = getWidth();
            final float h = getHeight();
            if (w <= 0 || h <= 0) return;
            path.reset();
            path.moveTo(w / 2f, 0);
            path.lineTo(w, h);
            path.lineTo(0, h);
            path.close();
            canvas.drawPath(path, fillPaint);
            canvas.drawPath(path, strokePaint);
        }

        private float dp(float v) {
            return v * getResources().getDisplayMetrics().density;
        }
    }

    /** The rotation the indicator is currently animating towards
     *  (unbounded -- the shortest-path delta is applied to it, so a
     *  flip from 270 to 0 goes 90° forward, never 270° back). */
    private float currentRotation = 0f;

    public OutputDirectionView(Context context) {
        super(context);
        init(context);
    }

    public OutputDirectionView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    private void init(Context context) {
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        final TriangleView triangle = new TriangleView(context);
        addView(triangle, new LayoutParams((int) dp(16), (int) dp(12)));
        final TextView label = new TextView(context);
        label.setText("照片输出方向");
        label.setTextSize(10);
        label.setTextColor(0xFFF4F4F6);
        label.setShadowLayer(dp(2), 0, dp(1), 0x88000000);
        label.setGravity(Gravity.CENTER);
        final LayoutParams labelLp = new LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        labelLp.topMargin = (int) dp(2);
        addView(label, labelLp);
    }

    /** Point the triangle at the finished photo's "up": rotation in
     *  clockwise degrees (0 tip up, 90 tip right, 180 tip down, 270
     *  tip left). Animated (~180 ms) along the shortest path, so the
     *  indicator never spins the long way round. */
    public void setDirectionRotation(float targetDeg) {
        float delta = (targetDeg - currentRotation) % 360f;
        if (delta > 180f) delta -= 360f;
        if (delta < -180f) delta += 360f;
        final float to = currentRotation + delta;
        currentRotation = to;
        animate().rotation(to).setDuration(180).start();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
