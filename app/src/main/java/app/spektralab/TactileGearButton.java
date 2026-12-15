package app.spektralab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * Phase 4: the top bar's settings button -- a 36dp tactile rounded
 * rectangle (12dp radius, panel fill) with a drawn gear icon, no text.
 * Pressing sinks it 2.5dp (the prototype's .mech press). The gear is
 * a solid cog silhouette (filled path, eight trapezoid teeth, centre
 * hole): the first build drew it as hollow stroke outlines and it
 * read as a spiky flower instead of a gear. Console 2001: metal
 * plate with an engraved indigo cog.
 */
public class TactileGearButton extends View {

    private static final float SIZE_DP = 36f;
    private static final float RADIUS_DP = 12f;
    /** Cog silhouette, centred on the 36dp button. */
    private static final float CENTER_DP = 18f;
    private static final float COG_ROOT_DP = 7f;
    private static final float COG_OUTER_DP = 10f;
    private static final float COG_HOLE_DP = 2.5f;

    private TactileTheme theme;
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cogPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint holePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();
    private final android.graphics.Path cogPath =
            new android.graphics.Path();

    public TactileGearButton(Context context) {
        super(context);
        theme = TactileTheme.load(context);
        setClickable(true);
        cogPaint.setStyle(Paint.Style.FILL);
        holePaint.setStyle(Paint.Style.FILL);
        buildCogPath();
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

    /** Eight trapezoid teeth alternating between the root and outer
     *  radii, centred on (18dp, 18dp). Built once; onDraw only
     *  translates it to the view's actual centre. */
    private void buildCogPath() {
        final float cx = dp(CENTER_DP);
        final float cy = dp(CENTER_DP);
        final float rootR = dp(COG_ROOT_DP);
        final float outerR = dp(COG_OUTER_DP);
        boolean first = true;
        for (int i = 0; i < 8; i++) {
            final float a = (float) Math.toRadians(i * 45f);
            final float[] angles = {
                a - (float) Math.toRadians(11),
                a - (float) Math.toRadians(7),
                a + (float) Math.toRadians(7),
                a + (float) Math.toRadians(11)};
            final float[] radii = {rootR, outerR, outerR, rootR};
            for (int k = 0; k < 4; k++) {
                final float px = cx + radii[k]
                        * (float) Math.cos(angles[k]);
                final float py = cy + radii[k]
                        * (float) Math.sin(angles[k]);
                if (first) {
                    cogPath.moveTo(px, py);
                    first = false;
                } else {
                    cogPath.lineTo(px, py);
                }
            }
        }
        cogPath.close();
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
        // Hard clip: nothing in this view may draw outside its own
        // bounds.
        canvas.save();
        canvas.clipRect(0, 0, w, h);
        if (t.console2001 && isPressed()) canvas.translate(0f, dp(2f));
        final float radius = t.console2001 ? dp(8f) : dp(RADIUS_DP);
        final float density = getResources().getDisplayMetrics().density;
        // Panel fill, darker top edge, lighter bottom edge (Console
        // 2001: raised metal plate).
        tmpRect.set(0, 0, w, h);
        if (t.console2001) {
            Console2001Drawable.drawMetal(canvas, tmpRect, radius,
                    density, Console2001Drawable.variantOf(t));
        } else {
            fillPaint.setColor(t.surfaceContainer);
            canvas.drawRoundRect(tmpRect, radius, radius, fillPaint);
        }
        edgePaint.setColor(t.console2001 ? 0x00000000 : t.shadowDark);
        edgePaint.setStrokeWidth(Math.max(1f, dp(1.5f)));
        // The edge lines must end where the corner curve begins
        // (x = radius): the old 6dp inset let the line ends float
        // outside the rounded corners, past the curve.
        canvas.drawLine(radius, dp(1.5f), w - radius, dp(1.5f), edgePaint);
        edgePaint.setColor(t.console2001 ? 0x00000000 : t.shadowLight);
        canvas.drawLine(radius, h - dp(1.5f), w - radius, h - dp(1.5f),
                edgePaint);
        // Gear: solid cog silhouette + centre hole in the panel
        // colour, so it reads as a gear at a glance.
        final float cx = w / 2f;
        final float cy = h / 2f;
        canvas.save();
        canvas.translate(cx - dp(CENTER_DP), cy - dp(CENTER_DP));
        cogPaint.setColor(t.console2001 ? t.retroEngraved()
                : t.onSurface);
        canvas.drawPath(cogPath, cogPaint);
        canvas.restore();
        holePaint.setColor(t.console2001
                ? (t.creamConsole ? 0xFFF0DCBA : 0xFFA9B9E8)
                : t.surfaceContainer);
        canvas.drawCircle(cx, cy, dp(COG_HOLE_DP), holePaint);
        canvas.restore();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
