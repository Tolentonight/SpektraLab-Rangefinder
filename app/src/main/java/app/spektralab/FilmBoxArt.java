package app.spektralab;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;

import app.spektralab.engine.FotuFilm;

import java.util.ArrayList;
import java.util.List;

/**
 * Phase 3: the film cartridge artwork.
 *
 * <p>One static draw routine that paints a miniature film box -- the
 * classic packaging, not a text list. Each brand gets its own scheme:
 * Kodak yellow + black band + red stripe, Fujifilm green + white band,
 * black-and-white silver, and a dark neutral box for anything else
 * (including Fotufilm stocks whose brand is unknown). The box carries the
 * brand, the film code, and a small "135 · 36EXP" foot -- the way a real
 * 35 mm box does.
 *
 * <p>Used by the cartridge window (FilmCartridgeView), the drawer cells
 * (FilmDrawerView, via a small static box view), and anywhere else a film
 * needs a face. All drawing is plain Canvas; the text size auto-fits the
 * box so long stock names (Fotufilm's) never overflow.
 */
public final class FilmBoxArt {

    public static final int SCHEME_KODAK = 0;
    public static final int SCHEME_FUJI = 1;
    public static final int SCHEME_BW = 2;
    public static final int SCHEME_GENERIC = 3;

    /** One film, as a box. stockId is the id the render path uses
     *  (engine-1 id, or "fotu:<id>"); code is the short text on the box. */
    public static final class FilmInfo {
        public final String stockId;
        public final String brand;
        public final String code;
        public final String name;
        public final int scheme;

        public FilmInfo(String stockId, String brand, String code,
                        String name, int scheme) {
            this.stockId = stockId;
            this.brand = brand;
            this.code = code;
            this.name = name;
            this.scheme = scheme;
        }
    }

    private FilmBoxArt() {
    }

    /** Brand -> scheme, from the id or the brand string. */
    public static int schemeFor(String brand, String id) {
        final String b = brand == null ? "" : brand.toLowerCase(
                java.util.Locale.US);
        final String s = id == null ? "" : id.toLowerCase(java.util.Locale.US);
        if (b.contains("kodak") || s.startsWith("kodak_")) return SCHEME_KODAK;
        if (b.contains("fuji") || s.startsWith("fujifilm_")) return SCHEME_FUJI;
        if (b.contains("ilford") || b.contains("kentmere") || b.contains("foma")
                || s.contains("bw") || s.contains("black")) return SCHEME_BW;
        return SCHEME_GENERIC;
    }

    public static FilmInfo fromPreset(FilmPresets.Preset preset) {
        final String id = preset.filmStock;
        final String brand = id.startsWith("kodak_") ? "KODAK"
                : id.startsWith("fujifilm_") ? "FUJIFILM" : "";
        return new FilmInfo(id, brand, preset.displayName.toUpperCase(
                java.util.Locale.US), preset.displayName,
                schemeFor(brand, id));
    }

    public static FilmInfo fromStock(FotuFilm.Stock stock) {
        final String id = FotuFilm.PREFIX + stock.id;
        final String brand = stock.brand == null ? "" : stock.brand;
        return new FilmInfo(id, brand, stock.name.toUpperCase(
                java.util.Locale.US), stock.name, schemeFor(brand, stock.id));
    }

    public static List<FilmInfo> presetsToInfos(List<FilmPresets.Preset> presets) {
        final ArrayList<FilmInfo> out = new ArrayList<>(presets.size());
        for (FilmPresets.Preset p : presets) out.add(fromPreset(p));
        return out;
    }

    public static List<FilmInfo> stocksToInfos(List<FotuFilm.Stock> stocks) {
        final ArrayList<FilmInfo> out = new ArrayList<>(stocks.size());
        for (FotuFilm.Stock s : stocks) out.add(fromStock(s));
        return out;
    }

    /** Find a FilmInfo by stock id in a list, or null. */
    public static FilmInfo find(List<FilmInfo> infos, String stockId) {
        if (infos == null || stockId == null) return null;
        for (FilmInfo info : infos) {
            if (stockId.equals(info.stockId)) return info;
        }
        return null;
    }

    /**
     * Paint the box into rect. The box is clipped to a rounded rect
     * (radius 6dp); the caller draws any slot/frame around it.
     */
    public static void drawBox(Canvas canvas, RectF rect, FilmInfo info,
                               float density) {
        if (info == null) return;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float radius = 6f * density;

        // --- body ---
        final int body;
        final int band;
        final int bandText;
        final int codeText;
        final int stripe;
        switch (info.scheme) {
            case SCHEME_KODAK:
                body = 0xFFFFD200;
                band = 0xFF111111;
                bandText = 0xFFFFFFFF;
                codeText = 0xFF111111;
                stripe = 0xFFE30613;
                break;
            case SCHEME_FUJI:
                body = 0xFF00855A;
                band = 0xFFFFFFFF;
                bandText = 0xFF00855A;
                codeText = 0xFFFFFFFF;
                stripe = 0xFFFFFFFF;
                break;
            case SCHEME_BW:
                body = 0xFFD8D8D8;
                band = 0xFF111111;
                bandText = 0xFFFFFFFF;
                codeText = 0xFF111111;
                stripe = 0xFF111111;
                break;
            case SCHEME_GENERIC:
            default:
                body = 0xFF2A2A2E;
                band = 0xFFFFD200;
                bandText = 0xFF232323;
                codeText = 0xFFFFFFFF;
                stripe = 0xFFFFD200;
                break;
        }
        canvas.save();
        final Path clip = new Path();
        clip.addRoundRect(rect, radius, radius, Path.Direction.CW);
        canvas.clipPath(clip);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(body);
        canvas.drawRect(rect, paint);

        // --- top brand band (28% of the height) ---
        final float bandH = rect.height() * 0.28f;
        paint.setColor(band);
        canvas.drawRect(rect.left, rect.top, rect.right, rect.top + bandH, paint);
        final String brand = info.brand == null || info.brand.isEmpty()
                ? (info.scheme == SCHEME_GENERIC ? "FOTUFILM" : "")
                : info.brand.toUpperCase(java.util.Locale.US);
        if (!brand.isEmpty()) {
            paint.setColor(bandText);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setFakeBoldText(true);
            paint.setTextSize(fitTextSize(paint, brand, rect.width() * 0.85f,
                    11f * density));
            canvas.drawText(brand, rect.centerX(),
                    rect.top + bandH / 2f + paint.getTextSize() * 0.35f, paint);
            paint.setFakeBoldText(false);
        }

        // --- accent stripe under the band ---
        paint.setColor(stripe);
        canvas.drawRect(rect.left, rect.top + bandH, rect.right,
                rect.top + bandH + 2.5f * density, paint);

        // --- film code (auto-fit) ---
        paint.setColor(codeText);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setFakeBoldText(true);
        final float codeSize = fitTextSize(paint, info.code,
                rect.width() * 0.88f, 13f * density);
        paint.setTextSize(codeSize);
        canvas.drawText(info.code, rect.centerX(),
                rect.top + bandH + (rect.height() - bandH) * 0.55f
                        + codeSize * 0.35f, paint);
        paint.setFakeBoldText(false);

        // --- foot: "135 · 36EXP" ---
        paint.setColor(codeText);
        paint.setAlpha(180);
        paint.setTextSize(8f * density);
        canvas.drawText("135 · 36EXP", rect.centerX(),
                rect.bottom - 4f * density, paint);
        paint.setAlpha(255);

        // --- top highlight + bottom shade (the box's 2.5D light) ---
        final LinearGradient hi = new LinearGradient(0, rect.top, 0,
                rect.top + rect.height() * 0.3f,
                new int[]{0x2EFFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP);
        paint.setShader(hi);
        canvas.drawRect(rect, paint);
        final LinearGradient lo = new LinearGradient(0,
                rect.bottom - rect.height() * 0.3f, 0, rect.bottom,
                new int[]{0x00000000, 0x33000000}, null, Shader.TileMode.CLAMP);
        paint.setShader(lo);
        canvas.drawRect(rect, paint);
        paint.setShader(null);
        canvas.restore();

        // --- groove outline ---
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1f * density);
        paint.setColor(0x66000000);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    /** Largest text size (up to maxPx) at which text fits in maxWidth. */
    private static float fitTextSize(Paint paint, String text,
                                     float maxWidth, float maxPx) {
        float size = maxPx;
        paint.setTextSize(size);
        while (size > 6f && paint.measureText(text) > maxWidth) {
            size -= 0.5f;
            paint.setTextSize(size);
        }
        return size;
    }
}
