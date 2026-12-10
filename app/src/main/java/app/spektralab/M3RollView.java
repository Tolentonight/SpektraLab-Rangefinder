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
import android.view.View;

/**
 * Bottom-left deck window on the camera page.
 *
 * <p>Normal mode: the latest finished photo as a thumbnail, with a shot
 * count badge at the bottom right. Realistic film mode: the thumbnail
 * is hidden and the roll count ("shot/size") and state label are shown
 * instead. Flat Material 3 only -- a surfaceContainer card with a 16dp
 * radius and a 1dp outlineVariant stroke. No shadow layer, no gradients.
 * Colours come only from {@link M3Theme}.
 */
public class M3RollView extends View {

    private M3Theme theme;
    private boolean realistic;
    private Bitmap thumbnail;
    private int shotCount;
    private int rollShot;
    private int rollSize;
    private String rollState;

    private final Paint cardFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cardStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final Path mountainPath = new Path();
    private final RectF tmpRect = new RectF();
    private final RectF picRect = new RectF();
    private final Rect tmpSrc = new Rect();

    public M3RollView(Context context) {
        super(context);
        theme = M3Theme.load(context);
        cardStroke.setStyle(Paint.Style.STROKE);
        textPaint.setTextAlign(Paint.Align.CENTER);
        badgeText.setTextAlign(Paint.Align.CENTER);
    }

    /** Re-tint from a new theme. */
    public void setTheme(M3Theme t) {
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

    /** Normal mode badge; hidden when count is 0 or less. */
    public void setShotCount(int count) {
        shotCount = count;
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

    /** The activity gives exact width/height; fall back to 74x62dp. */
    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(resolveSize((int) dp(74), widthMeasureSpec),
                resolveSize((int) dp(62), heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        final int w = getWidth();
        final int h = getHeight();
        if (w <= 0 || h <= 0) return;
        // Card: surfaceContainer fill, 1dp outlineVariant stroke.
        final float radius = dp(16);
        final float half = dp(1) / 2f;
        tmpRect.set(half, half, w - half, h - half);
        cardFill.setColor(theme.surfaceContainer);
        canvas.drawRoundRect(tmpRect, radius, radius, cardFill);
        cardStroke.setColor(theme.outlineVariant);
        cardStroke.setStrokeWidth(Math.max(1f, dp(1)));
        canvas.drawRoundRect(tmpRect, radius, radius, cardStroke);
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
        clipPath.addRoundRect(tmpRect, dp(12), dp(12), Path.Direction.CW);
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
        if (shotCount > 0) drawBadge(canvas, w, h);
    }

    /** Simple picture glyph: outline rect, sun circle, mountain. */
    private void drawPlaceholder(Canvas canvas, RectF area) {
        final float cx = area.centerX();
        final float cy = area.centerY();
        final float rw = area.width() * 0.28f;
        final float rh = area.height() * 0.30f;
        glyphPaint.setColor(theme.onSurfaceVariant);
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

    private void drawBadge(Canvas canvas, int w, int h) {
        final String text = String.valueOf(shotCount);
        badgeText.setColor(theme.inverseOnSurface);
        badgeText.setTypeface(AppFonts.forStyle(getContext(), Typeface.BOLD));
        badgeText.setTextSize(sp(11));
        final float tw = badgeText.measureText(text);
        final float bw = tw + dp(12);
        final float bh = dp(18);
        final float right = w - dp(6);
        final float bottom = h - dp(6);
        tmpRect.set(right - bw, bottom - bh, right, bottom);
        badgeFill.setColor(M3Theme.alpha(theme.inverseSurface, 0.87f));
        canvas.drawRoundRect(tmpRect, bh / 2f, bh / 2f, badgeFill);
        final Paint.FontMetrics fm = badgeText.getFontMetrics();
        final float ty = tmpRect.centerY() - (fm.ascent + fm.descent) / 2f;
        canvas.drawText(text, tmpRect.centerX(), ty, badgeText);
    }

    private void drawRoll(Canvas canvas, int w, int h) {
        final String count = rollShot + "/" + rollSize;
        final boolean hasLabel = !TextUtils.isEmpty(rollState);
        textPaint.setTypeface(AppFonts.forStyle(getContext(), Typeface.BOLD));
        textPaint.setTextSize(sp(18));
        textPaint.setColor(theme.onSurface);
        final Paint.FontMetrics fmCount = textPaint.getFontMetrics();
        final float countH = fmCount.descent - fmCount.ascent;
        float labelH = 0f;
        Paint.FontMetrics fmLabel = null;
        if (hasLabel) {
            textPaint.setTypeface(AppFonts.forStyle(getContext(), Typeface.NORMAL));
            textPaint.setTextSize(sp(11));
            textPaint.setColor(theme.onSurfaceVariant);
            fmLabel = textPaint.getFontMetrics();
            labelH = fmLabel.descent - fmLabel.ascent;
        }
        final float gap = hasLabel ? dp(2) : 0f;
        final float totalH = countH + gap + labelH;
        final float blockTop = (h - totalH) / 2f;
        final float cx = w / 2f;
        textPaint.setTypeface(AppFonts.forStyle(getContext(), Typeface.BOLD));
        textPaint.setTextSize(sp(18));
        textPaint.setColor(theme.onSurface);
        canvas.drawText(count, cx, blockTop - fmCount.ascent, textPaint);
        if (hasLabel && fmLabel != null) {
            textPaint.setTypeface(AppFonts.forStyle(getContext(), Typeface.NORMAL));
            textPaint.setTextSize(sp(11));
            textPaint.setColor(theme.onSurfaceVariant);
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
