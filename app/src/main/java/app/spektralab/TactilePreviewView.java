package app.spektralab;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;

/**
 * Phase 4: the bottom-left deck window -- the prototype's preview box
 * (62x62dp, 15dp radius). Normal mode shows the latest finished photo
 * as a thumbnail; realistic film mode hides the thumbnail and shows
 * the roll count ("shot/size") with the roll state under it. Pressing
 * sinks it 2.5dp (the prototype's .mech press). No stroke, no badge:
 * the prototype's box is a plain inset panel with the picture or the
 * count only. Console 2001: the card is a carbon-black halftone
 * LED window -- amber count digits, pale state label; the thumbnail
 * sits in the same carbon frame.
 */
public class TactilePreviewView extends View {

    private TactileTheme theme;
    private boolean realistic;
    private Bitmap thumbnail;
    private int rollShot;
    private int rollSize;
    private String rollState;

    private final Paint cardFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final Path mountainPath = new Path();
    private final RectF tmpRect = new RectF();
    private final RectF picRect = new RectF();
    private final Rect tmpSrc = new Rect();

    public TactilePreviewView(Context context) {
        super(context);
        theme = TactileTheme.load(context);
        setClickable(true);
        textPaint.setTextAlign(Paint.Align.CENTER);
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

    /** Re-tint from a new theme. */
    public void setTheme(TactileTheme t) {
        if (t == null) return;
        theme = t;
        invalidate();
    }

    /** false = normal (thumbnail), true = realistic film roll. */
    public void setMode(boolean realistic) {
        this.realistic = realistic;
        invalidate();
    }

    /** Normal mode only; null shows the placeholder glyph. */
    public void setThumbnail(Bitmap bmp) {
        thumbnail = bmp;
        invalidate();
    }

    /** Realistic mode count, shown as "shot/size". */
    public void setRollCount(int shot, int size) {
        rollShot = shot;
        rollSize = size;
        invalidate();
    }

    /** Realistic mode small label under the count (e.g. "盲拍胶卷"). */
    public void setRollState(String text) {
        rollState = text;
        invalidate();
    }

    /** Disabled dims the whole window to 38% alpha. */
    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.38f);
    }

    /** The activity gives exact width/height; fall back to 62x62dp. */
    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(resolveSize((int) dp(62), widthMeasureSpec),
                resolveSize((int) dp(62), heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        final int w = getWidth();
        final int h = getHeight();
        if (w <= 0 || h <= 0) return;
        // Card: panel fill, 15dp radius, no stroke (the prototype's
        // box has no heavy outline).
        final float radius = theme.console2001 ? dp(7) : dp(15);
        tmpRect.set(0, 0, w, h);
        if (theme.console2001) {
            Console2001Drawable.drawCarbon(canvas, tmpRect, radius,
                    getResources().getDisplayMetrics().density,
                    Console2001Drawable.variantOf(theme));
        } else {
            cardFill.setColor(theme.surfaceContainer);
            canvas.drawRoundRect(tmpRect, radius, radius, cardFill);
        }
        if (realistic) {
            drawRoll(canvas, w, h);
        } else {
            drawThumbnail(canvas, w, h);
        }
    }

    private void drawThumbnail(Canvas canvas, int w, int h) {
        final float inset = dp(4);
        tmpRect.set(inset, inset, w - inset, h - inset);
        canvas.save();
        clipPath.reset();
        final float tr = theme.console2001 ? dp(4) : dp(12);
        clipPath.addRoundRect(tmpRect, tr, tr, Path.Direction.CW);
        canvas.clipPath(clipPath);
        if (thumbnail != null && !thumbnail.isRecycled()) {
            // Centre-crop the bitmap into the clipped area.
            final int bw = thumbnail.getWidth();
            final int bh = thumbnail.getHeight();
            final float scale = Math.max(
                    tmpRect.width() / bw, tmpRect.height() / bh);
            final float sw = tmpRect.width() / scale;
            final float sh = tmpRect.height() / scale;
            tmpSrc.set((int) ((bw - sw) / 2f), (int) ((bh - sh) / 2f),
                    (int) ((bw + sw) / 2f), (int) ((bh + sh) / 2f));
            canvas.drawBitmap(thumbnail, tmpSrc, tmpRect, null);
        } else {
            drawPlaceholder(canvas, tmpRect);
        }
        canvas.restore();
    }

    /** Simple picture glyph: outline rect, sun circle, mountain. */
    private void drawPlaceholder(Canvas canvas, RectF area) {
        final float cx = area.centerX();
        final float cy = area.centerY();
        final float rw = area.width() * 0.28f;
        final float rh = area.height() * 0.30f;
        glyphPaint.setColor(theme.console2001
                ? theme.retroPale() : theme.onSurfaceVariant);
        glyphPaint.setStyle(Paint.Style.STROKE);
        glyphPaint.setStrokeWidth(Math.max(1f, dp(1.5f)));
        picRect.set(cx - rw, cy - rh, cx + rw, cy + rh);
        canvas.drawRoundRect(picRect, dp(6), dp(6), glyphPaint);
        glyphPaint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(cx + rw * 0.45f, cy - rh * 0.45f,
                dp(4), glyphPaint);
        mountainPath.reset();
        mountainPath.moveTo(cx - rw + dp(4), cy + rh - dp(3));
        mountainPath.lineTo(cx - rw * 0.15f, cy - rh * 0.05f);
        mountainPath.lineTo(cx + rw * 0.25f, cy + rh * 0.45f);
        mountainPath.lineTo(cx + rw * 0.55f, cy + rh * 0.05f);
        mountainPath.lineTo(cx + rw - dp(4), cy + rh - dp(3));
        mountainPath.close();
        canvas.drawPath(mountainPath, glyphPaint);
    }

    private void drawRoll(Canvas canvas, int w, int h) {
        final String count = rollShot + "/" + rollSize;
        final boolean hasLabel = !TextUtils.isEmpty(rollState);
        textPaint.setTypeface(theme.console2001
                ? android.graphics.Typeface.MONOSPACE
                : AppFonts.forStyle(getContext(), Typeface.BOLD));
        textPaint.setTextSize(sp(theme.console2001 ? 19f : 13.5f));
        textPaint.setColor(theme.console2001
                ? theme.retroWayfinding() : theme.onSurface);
        final Paint.FontMetrics fmCount = textPaint.getFontMetrics();
        final float countH = fmCount.descent - fmCount.ascent;
        float labelH = 0f;
        Paint.FontMetrics fmLabel = null;
        if (hasLabel) {
            textPaint.setTypeface(AppFonts.forStyle(getContext(), Typeface.NORMAL));
            textPaint.setTextSize(sp(9));
            textPaint.setColor(theme.console2001
                    ? theme.retroPale()
                    : theme.onSurfaceVariant);
            fmLabel = textPaint.getFontMetrics();
            labelH = fmLabel.descent - fmLabel.ascent;
        }
        final float gap = hasLabel ? dp(2) : 0f;
        final float totalH = countH + gap + labelH;
        final float blockTop = (h - totalH) / 2f;
        final float cx = w / 2f;
        textPaint.setTypeface(theme.console2001
                ? android.graphics.Typeface.MONOSPACE
                : AppFonts.forStyle(getContext(), Typeface.BOLD));
        textPaint.setTextSize(sp(theme.console2001 ? 19f : 13.5f));
        textPaint.setColor(theme.console2001
                ? theme.retroWayfinding() : theme.onSurface);
        if (theme.console2001) {
            textPaint.setShadowLayer(dp(5f), 0f, 0f,
                    theme.retroWayfinding());
        }
        canvas.drawText(count, cx, blockTop - fmCount.ascent, textPaint);
        textPaint.clearShadowLayer();
        if (hasLabel && fmLabel != null) {
            textPaint.setTypeface(AppFonts.forStyle(getContext(), Typeface.NORMAL));
            textPaint.setTextSize(sp(9));
            textPaint.setColor(theme.console2001
                    ? theme.retroPale()
                    : theme.onSurfaceVariant);
            canvas.drawText(rollState, cx,
                    blockTop + countH + gap - fmLabel.ascent, textPaint);
        }
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private float sp(float v) {
        return v * getResources().getDisplayMetrics().scaledDensity;
    }
}
