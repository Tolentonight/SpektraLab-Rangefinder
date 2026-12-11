package app.spektralab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

/**
 * An HSV colour picker: a saturation/value square over the current hue,
 * plus a hue bar underneath. Drawn with Canvas gradients only (no
 * bitmaps): the square is the hue colour, then a white-to-transparent
 * horizontal wash for saturation, then a transparent-to-black vertical
 * wash for value; the bar is a rainbow gradient.
 *
 * <p>Touch in the square sets S/V, touch in the bar sets H. The
 * listener fires on every move so the caller can live-preview the
 * colour; the caller decides when to save it. setColor() updates the
 * handles without firing the listener.
 */
public class HsvColorPickerView extends View {

    /** Fired on every touch-driven colour change (not on setColor). */
    public interface OnColorChangedListener {
        void onColorChanged(int color);
    }

    private static final float HUE_BAR_DP = 28f;
    private static final float GAP_DP = 12f;
    private static final float HANDLE_R_DP = 10f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] hsv = new float[]{0f, 1f, 1f};
    private OnColorChangedListener listener;

    private final RectF squareRect = new RectF();
    private final RectF hueRect = new RectF();
    private LinearGradient satShader;
    private LinearGradient valShader;
    private LinearGradient hueShader;
    private int squareW;
    private int squareH;

    public HsvColorPickerView(Context context) {
        super(context);
        setClickable(true);
        handlePaint.setStyle(Paint.Style.STROKE);
        handlePaint.setStrokeWidth(dp(2f));
        handlePaint.setColor(0xFFFFFFFF);
    }

    public void setOnColorChangedListener(OnColorChangedListener l) {
        listener = l;
    }

    /** Set the colour (handles move, no listener fire). */
    public void setColor(int color) {
        Color.colorToHSV(color, hsv);
        rebuildShaders();
        invalidate();
    }

    /** The currently picked colour (opaque). */
    public int getColor() {
        return Color.HSVToColor(hsv);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        final int w = MeasureSpec.getSize(widthMeasureSpec);
        // Square on top, hue bar below with a gap.
        final int h = w + (int) dp(HUE_BAR_DP + GAP_DP);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        squareRect.set(0, 0, w, w);
        final float barTop = w + dp(GAP_DP);
        hueRect.set(0, barTop, w, barTop + dp(HUE_BAR_DP));
        squareW = w;
        squareH = w;
        rebuildShaders();
    }

    private void rebuildShaders() {
        if (squareW <= 0) return;
        final int hueColor = Color.HSVToColor(new float[]{hsv[0], 1f, 1f});
        satShader = new LinearGradient(0, 0, squareW, 0,
                new int[]{0xFFFFFFFF, hueColor},
                null, Shader.TileMode.CLAMP);
        valShader = new LinearGradient(0, 0, 0, squareH,
                new int[]{0x00000000, 0xFF000000},
                null, Shader.TileMode.CLAMP);
        hueShader = new LinearGradient(0, 0, squareW, 0,
                new int[]{0xFFFF0000, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF,
                        0xFF0000FF, 0xFFFF00FF, 0xFFFF0000},
                null, Shader.TileMode.CLAMP);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (squareW <= 0) return;
        final int hueColor = Color.HSVToColor(new float[]{hsv[0], 1f, 1f});

        // Saturation/value square: hue, then white wash (S), then
        // black wash (V).
        paint.setShader(null);
        paint.setColor(hueColor);
        canvas.drawRect(squareRect, paint);
        paint.setShader(satShader);
        canvas.drawRect(squareRect, paint);
        paint.setShader(valShader);
        canvas.drawRect(squareRect, paint);
        paint.setShader(null);

        // Hue bar.
        paint.setShader(hueShader);
        canvas.drawRoundRect(hueRect, dp(6), dp(6), paint);
        paint.setShader(null);

        // SV handle: white ring with a dark rim, at the picked point.
        final float sx = squareRect.left + hsv[1] * squareRect.width();
        final float sy = squareRect.top + (1f - hsv[2]) * squareRect.height();
        handlePaint.setColor(0xFF000000);
        handlePaint.setAlpha(90);
        canvas.drawCircle(sx, sy, dp(HANDLE_R_DP) + dp(1.5f), handlePaint);
        handlePaint.setColor(0xFFFFFFFF);
        handlePaint.setAlpha(255);
        canvas.drawCircle(sx, sy, dp(HANDLE_R_DP), handlePaint);

        // Hue handle: a white vertical tick on the bar.
        final float hx = hueRect.left + (hsv[0] / 360f) * hueRect.width();
        handlePaint.setStrokeWidth(dp(3f));
        canvas.drawLine(hx, hueRect.top - dp(2), hx,
                hueRect.bottom + dp(2), handlePaint);
        handlePaint.setStrokeWidth(dp(2f));
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        final int action = event.getActionMasked();
        if (action != MotionEvent.ACTION_DOWN
                && action != MotionEvent.ACTION_MOVE) {
            return super.onTouchEvent(event);
        }
        final float x = event.getX();
        final float y = event.getY();
        if (squareRect.contains(x, y)) {
            hsv[1] = clamp((x - squareRect.left) / squareRect.width(),
                    0f, 1f);
            hsv[2] = clamp(1f - (y - squareRect.top)
                    / squareRect.height(), 0f, 1f);
        } else if (hueRect.contains(x, y)) {
            hsv[0] = clamp((x - hueRect.left) / hueRect.width(),
                    0f, 1f) * 360f;
            rebuildShaders();
        } else {
            return true;
        }
        invalidate();
        if (listener != null) listener.onColorChanged(getColor());
        return true;
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private float dp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }
}
