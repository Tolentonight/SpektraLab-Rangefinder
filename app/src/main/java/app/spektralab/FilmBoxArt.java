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
 * Phase 3 (polish): the film cartridge artwork, translated from the
 * HTML/CSS prototype (renderFilmCanisterFace / renderFilmBoxGrid).
 *
 * <p>One static draw routine that paints a miniature film box -- the
 * classic packaging, not a text list. Layout (prototype):
 *
 * <ul>
 *   <li>top band (boxTop): brand on the left, short code on the right,
 *       white bold 8sp;</li>
 *   <li>accent stripe (boxStripe, 4dp) under the band;</li>
 *   <li>film name (boxText, bold, auto-fit) in the middle;</li>
 *   <li>ISO line (boxText, 8sp, 0.8 opacity) under the name.</li>
 * </ul>
 *
 * <p>Colours are the prototype's exact film values: Kodak = Portra 400
 * (yellow body #F5B818, black top #1C1D21, red stripe #D93829), Fuji =
 * Superia X-TRA (green body #248A5E, green top #1B6B4A, white stripe),
 * B&amp;W = HP5 Plus (silver body #E3E5E8, black top, red stripe),
 * generic/dark = Cinestill 800T (dark body #272A36, black top, red
 * stripe). The box itself has no outline -- the slot or the drawer
 * card provides the frame.
 *
 * <p>Used by the cartridge window (FilmCartridgeView) and the drawer
 * cells (FilmDrawerView). All drawing is plain Canvas.
 */
public final class FilmBoxArt {

    public static final int SCHEME_KODAK = 0;
    public static final int SCHEME_FUJI = 1;
    public static final int SCHEME_BW = 2;
    public static final int SCHEME_GENERIC = 3;

    /** One film, as a box. stockId is the id the render path uses
     *  (engine-1 id, or "fotu:<id>"); code is the short text on the box
     *  (e.g. "P400"); iso is the spec line (e.g. "ISO 400 · 36EXP"). */
    public static final class FilmInfo {
        public final String stockId;
        public final String brand;
        public final String code;
        public final String name;
        public final String iso;
        public final int scheme;

        public FilmInfo(String stockId, String brand, String code,
                        String name, String iso, int scheme) {
            this.stockId = stockId;
            this.brand = brand;
            this.code = code;
            this.name = name;
            this.iso = iso;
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

    /** Short code from a display name, e.g. "Portra 400" -> "P400",
     *  "Vision3 50D" -> "V50D", "2383" -> "2383". */
    public static String shortCode(String displayName) {
        if (displayName == null || displayName.isEmpty()) return "";
        final String upper = displayName.toUpperCase(java.util.Locale.US);
        // Find the trailing number / number+letter (ISO or stock number).
        final java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("(\\d+[A-Z]?(?:\\+\\d)?)\\s*$")
                        .matcher(upper);
        String num = "";
        String word = upper;
        if (m.find()) {
            num = m.group(1);
            word = upper.substring(0, m.start()).trim();
        }
        if (word.isEmpty()) return num;
        final String first = word.substring(0, 1);
        // "Portra 800 +1" keeps its push suffix on the code.
        return first + num;
    }

    /** ISO line from a display name, e.g. "ISO 400 · 36EXP". */
    public static String isoLine(String displayName, boolean monochrome) {
        if (displayName == null) return "35MM · 36EXP";
        final java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("(\\d+)")
                        .matcher(displayName);
        if (m.find()) {
            return "ISO " + m.group(1)
                    + (monochrome ? " · B&W" : " · 36EXP");
        }
        return monochrome ? "B&W · 36EXP" : "35MM · 36EXP";
    }

    public static FilmInfo fromPreset(FilmPresets.Preset preset) {
        final String id = preset.filmStock;
        final String brand = id.startsWith("kodak_") ? "KODAK"
                : id.startsWith("fujifilm_") ? "FUJIFILM" : "";
        return new FilmInfo(id, brand, shortCode(preset.displayName),
                preset.displayName, isoLine(preset.displayName, false),
                schemeFor(brand, id));
    }

    public static FilmInfo fromStock(FotuFilm.Stock stock) {
        final String id = FotuFilm.PREFIX + stock.id;
        final String brand = stock.brand == null ? "" : stock.brand;
        final String sub = stock.subtitle == null ? "" : stock.subtitle;
        final String iso = !sub.isEmpty() && sub.length() <= 22 ? sub
                : isoLine(stock.name, stock.monochrome);
        return new FilmInfo(id, brand, shortCode(stock.name),
                stock.name, iso, schemeFor(brand, stock.id));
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
     * (radius 6dp); the caller draws any slot/frame around it. No
     * outline -- the prototype's box has none.
     */
    public static void drawBox(Canvas canvas, RectF rect, FilmInfo info,
                               float density) {
        if (info == null) return;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float radius = 6f * density;

        // --- prototype colours per scheme ---
        final int body;
        final int band;
        final int stripe;
        final int text;
        switch (info.scheme) {
            case SCHEME_KODAK: // Portra 400
                body = 0xFFF5B818;
                band = 0xFF1C1D21;
                stripe = 0xFFD93829;
                text = 0xFF181612;
                break;
            case SCHEME_FUJI: // Superia X-TRA
                body = 0xFF248A5E;
                band = 0xFF1B6B4A;
                stripe = 0xFFE8ECEF;
                text = 0xFFFFFFFF;
                break;
            case SCHEME_BW: // HP5 Plus
                body = 0xFFE3E5E8;
                band = 0xFF141518;
                stripe = 0xFFD43B2B;
                text = 0xFF141518;
                break;
            case SCHEME_GENERIC: // Cinestill 800T (dark)
            default:
                body = 0xFF272A36;
                band = 0xFF18191F;
                stripe = 0xFFFF3B30;
                text = 0xFFFFE5B4;
                break;
        }
        canvas.save();
        final Path clip = new Path();
        clip.addRoundRect(rect, radius, radius, Path.Direction.CW);
        canvas.clipPath(clip);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(body);
        canvas.drawRect(rect, paint);

        // --- top brand band: brand left, short code right ---
        final float bandH = rect.height() * 0.30f;
        paint.setColor(band);
        canvas.drawRect(rect.left, rect.top, rect.right, rect.top + bandH, paint);
        final String brand = info.brand == null || info.brand.isEmpty()
                ? (info.scheme == SCHEME_GENERIC ? "FOTUFILM" : "")
                : info.brand.toUpperCase(java.util.Locale.US);
        paint.setColor(0xFFFFFFFF);
        paint.setFakeBoldText(true);
        final float bandText = 8f * density;
        paint.setTextSize(bandText);
        if (!brand.isEmpty()) {
            paint.setTextAlign(Paint.Align.LEFT);
            canvas.drawText(brand, rect.left + 4f * density,
                    rect.top + bandH / 2f + bandText * 0.35f, paint);
        }
        if (info.code != null && !info.code.isEmpty()) {
            paint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(info.code, rect.right - 4f * density,
                    rect.top + bandH / 2f + bandText * 0.35f, paint);
        }
        paint.setFakeBoldText(false);

        // --- accent stripe under the band (4dp) ---
        paint.setColor(stripe);
        canvas.drawRect(rect.left, rect.top + bandH, rect.right,
                rect.top + bandH + 4f * density, paint);

        // --- film name (auto-fit, bold) ---
        paint.setColor(text);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setFakeBoldText(true);
        final float nameSize = fitTextSize(paint, info.name,
                rect.width() * 0.88f, 11f * density);
        paint.setTextSize(nameSize);
        final float nameY = rect.top + bandH + 4f * density
                + (rect.height() - bandH - 4f * density) * 0.42f;
        canvas.drawText(info.name, rect.centerX(), nameY, paint);
        paint.setFakeBoldText(false);

        // --- ISO line ---
        paint.setAlpha(204);
        paint.setTextSize(8f * density);
        canvas.drawText(info.iso == null ? "" : info.iso, rect.centerX(),
                nameY + 11f * density, paint);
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
