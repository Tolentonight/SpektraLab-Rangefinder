package app.spektralab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * Phase 4: the top bar's settings button -- a 36dp tactile square
 * (12dp radius, panel fill) with a drawn gear icon, no text. Pressing
 * sinks it 2.5dp (the prototype's .mech press). The gear is drawn
 * from primitives: an outer ring, eight teeth, and a centre ring.
 */
public class TactileGearButton extends View {

    private static final float SIZE_DP = 36f;
    private static final float RADIUS_DP = 12f;
    private static final float OUTER_R_DP = 8f;
    private static final float CENTRE_R_DP = 3f;
    private static final float STROKE_DP = 2f;

    private TactileTheme theme;
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gearPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();

    public TactileGearButton(Context context) {
        super(context);
        theme = TactileTheme.load(context);
        setClickable(true);
        gearPaint.setStyle(Paint.Style.STROKE);
        gearPaint.setStrokeWidth(dp(STROKE_DP));
        // The .mech press: sink 2.5dp on touch, spring back on release.
        // The listener returns false so the click still reaches the
        // activity's OnClickListener.
        setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    setTranslationX(dp(2.5f));
                    setTranslationY(dp(2.5f));
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    setTranslationX(0f);
                    setTranslationY(0f);
                    break;
                default:
                    break;
            }
            return false;
        });
    }

    public void setTheme(TactileTheme t) {
        if (t == null) return;
        theme = t;
        invalidate();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.38f);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(resolveSize((int) dp(SIZE_DP), widthMeasureSpec),
                resolveSize((int) dp(SIZE_DP), heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final TactileTheme t = theme;
        final float w = getWidth();
        final float h = getHeight();
        if (w <= 0 || h <= 0) return;
        final float radius = dp(RADIUS_DP);
        // Panel fill, darker top edge, lighter bottom edge.
        tmpRect.set(0, 0, w, h);
        fillPaint.setColor(t.surfaceContainer);
        canvas.drawRoundRect(tmpRect, radius, radius, fillPaint);
        edgePaint.setColor(t.shadowDark);
        edgePaint.setStrokeWidth(Math.max(1f, dp(1.5f)));
        canvas.drawLine(dp(6), dp(1.5f), w - dp(6), dp(1.5f), edgePaint);
        edgePaint.setColor(t.shadowLight);
        canvas.drawLine(dp(6), h - dp(1.5f), w - dp(6), h - dp(1.5f),
                edgePaint);
        // Gear: outer ring + eight teeth + centre ring.
        final float cx = w / 2f;
        final float cy = h / 2f;
        gearPaint.setColor(t.onSurface);
        canvas.drawCircle(cx, cy, dp(OUTER_R_DP), gearPaint);
        canvas.drawCircle(cx, cy, dp(CENTRE_R_DP), gearPaint);
        final float toothR = dp(OUTER_R_DP + 2f);
        final float toothW = dp(2.5f);
        final float toothH = dp(4f);
        for (int i = 0; i < 8; i++) {
            canvas.save();
            canvas.rotate(i * 45f, cx, cy);
            tmpRect.set(cx - toothW / 2f, cy - toothR - toothH / 2f,
                    cx + toothW / 2f, cy - toothR + toothH / 2f);
            canvas.drawRoundRect(tmpRect, toothW / 2f, toothW / 2f,
                    gearPaint);
            canvas.restore();
        }
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
