package app.spektralab;

import android.content.Context;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The film presets the camera page can switch between (Phase 2).
 *
 * <p>Since the 1.7.8fv migration the list is catalogue-driven: every
 * film in assets/resources/stock_catalog.json (125 stocks) with its
 * declared targetPrint (slides declare none and start on PAPER_SCAN),
 * plus the two legacy print stocks the camera has always offered as
 * films (2383/2393, which the catalogue files under prints). The
 * hard-coded 22 below remain only as the no-catalogue fallback, so a
 * missing asset degrades to the old shelf instead of an empty one.
 * Engine 1 only: fotu: stocks live in FotuFilm's own catalogue.
 */
public final class FilmPresets {

    public static final class Preset {
        public final String displayName;
        public final String filmStock;
        public final String printStock;

        public Preset(String displayName, String filmStock, String printStock) {
            this.displayName = displayName;
            this.filmStock = filmStock;
            this.printStock = printStock;
        }
    }

    private static final List<Preset> PRESETS;

    static {
        final List<Preset> list = new ArrayList<>();
        list.add(new Preset("Portra 400", "kodak_portra_400", "kodak_portra_endura"));
        list.add(new Preset("Portra 160", "kodak_portra_160", "kodak_portra_endura"));
        list.add(new Preset("Portra 800", "kodak_portra_800", "kodak_portra_endura"));
        list.add(new Preset("Portra 800 +1", "kodak_portra_800_push1", "kodak_portra_endura"));
        list.add(new Preset("Portra 800 +2", "kodak_portra_800_push2", "kodak_portra_endura"));
        list.add(new Preset("Ektar 100", "kodak_ektar_100", "kodak_portra_endura"));
        list.add(new Preset("Gold 200", "kodak_gold_200", "kodak_portra_endura"));
        list.add(new Preset("UltraMax 400", "kodak_ultramax_400", "kodak_portra_endura"));
        list.add(new Preset("Kodachrome 64", "kodak_kodachrome_64", "kodak_portra_endura"));
        list.add(new Preset("Ektachrome 100", "kodak_ektachrome_100", "kodak_portra_endura"));
        list.add(new Preset("2383", "kodak_2383", "kodak_portra_endura"));
        list.add(new Preset("2393", "kodak_2393", "kodak_portra_endura"));
        list.add(new Preset("Vision3 50D", "kodak_vision3_50d", "kodak_portra_endura"));
        list.add(new Preset("Vision3 250D", "kodak_vision3_250d", "kodak_portra_endura"));
        list.add(new Preset("Vision3 200T", "kodak_vision3_200t", "kodak_portra_endura"));
        list.add(new Preset("Vision3 500T", "kodak_vision3_500t", "kodak_portra_endura"));
        list.add(new Preset("Verita 200D", "kodak_verita_200d", "kodak_portra_endura"));
        list.add(new Preset("C200", "fujifilm_c200", "kodak_portra_endura"));
        list.add(new Preset("X-TRA 400", "fujifilm_xtra_400", "kodak_portra_endura"));
        list.add(new Preset("Pro 400H", "fujifilm_pro_400h", "kodak_portra_endura"));
        list.add(new Preset("Provia 100F", "fujifilm_provia_100f", "kodak_portra_endura"));
        list.add(new Preset("Velvia 100", "fujifilm_velvia_100", "kodak_portra_endura"));
        PRESETS = Collections.unmodifiableList(list);
    }

    private FilmPresets() {
    }

    /** Catalogue presets once ensureCatalog has run; null before. */
    private static volatile List<Preset> presetsCache = null;

    public static List<Preset> all() {
        final List<Preset> cached = presetsCache;
        return cached != null ? cached : PRESETS;
    }

    /** All engine-1 films the camera can shoot, catalogue order. */
    public static List<Preset> all(Context ctx) {
        ensureCatalog(ctx);
        return all();
    }

    public static Preset byFilm(String filmStock) {
        if (filmStock != null) {
            for (Preset p : all()) {
                if (p.filmStock.equals(filmStock)) return p;
            }
        }
        return PRESETS.get(0);
    }

    /** The preset after the given one, wrapping around to the first. */
    public static Preset nextAfter(String filmStock) {
        final List<Preset> list = all();
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).filmStock.equals(filmStock)) {
                return list.get((i + 1) % list.size());
            }
        }
        return list.get(0);
    }

    // ------------------------------------------------------------------
    // Paper / base catalogue (linkage): the same stock_catalog.json the
    // home editor reads (assets/resources/stock_catalog.json, "prints"
    // for the papers, "films" for each film's declared paper). The camera
    // used to hard-code Portra Endura for every film; the catalogue says
    // otherwise (Fuji -> Crystal Archive, black-and-white -> Ilford,
    // Vision3 -> 2383, slides -> no paper at all).
    // ------------------------------------------------------------------

    /** "No paper": scan the film directly. Must match MainActivity.PAPER_SCAN. */
    public static final String PAPER_SCAN = "__scan__";
    /** The paper the old hard-coded path used for every film. Must match
     *  FilmRenderService.DEFAULT_PAPER. */
    public static final String DEFAULT_PAPER = "kodak_portra_endura";
    /** The only black-and-white paper in the catalogue. Must match the
     *  mono side of MainActivity.paperFitsFilm. */
    public static final String MONO_PAPER = "ilford_multigrade_iv_rc";

    /** One paper/base entry: the id the render takes, the label the sheets
     *  show, and the one-line note. */
    public static final class Paper {
        public final String id;
        public final String label;
        public final String note;

        public Paper(String id, String label, String note) {
            this.id = id;
            this.label = label;
            this.note = note;
        }
    }

    private static final Object CATALOG_LOCK = new Object();
    private static boolean catalogLoaded = false;
    private static List<Paper> papersCache = Collections.emptyList();
    private static Map<String, String> declaredCache = Collections.emptyMap();
    private static Map<String, String> typeCache = Collections.emptyMap();

    /** All papers in catalogue order. Never empty: a missing asset falls
     *  back to the nine known print stocks. */
    public static List<Paper> papers(Context ctx) {
        ensureCatalog(ctx);
        return papersCache;
    }

    /** True when the id is a paper in the catalogue, or the no-paper mark. */
    public static boolean paperExists(Context ctx, String id) {
        if (PAPER_SCAN.equals(id)) return true;
        if (id == null) return false;
        for (Paper p : papers(ctx)) {
            if (p.id.equals(id)) return true;
        }
        return false;
    }

    /** The sheet label for a paper id, or the id itself when unknown. */
    public static String paperLabel(Context ctx, String id) {
        if (PAPER_SCAN.equals(id)) return "无相纸 · 直接看胶片";
        if (id == null) return "";
        for (Paper p : papers(ctx)) {
            if (p.id.equals(id)) return p.label;
        }
        return id;
    }

    /** The film's declared paper from the catalogue ("targetPrint"), or
     *  null when the film declares none (a slide) or is not in the
     *  catalogue. */
    public static String declaredPaper(Context ctx, String filmStock) {
        if (filmStock == null) return null;
        ensureCatalog(ctx);
        return declaredCache.get(filmStock);
    }

    /** True when the catalogue types the film as a slide ("positive"). */
    public static boolean isPositive(Context ctx, String filmStock) {
        if (filmStock == null) return false;
        ensureCatalog(ctx);
        if ("positive".equals(typeCache.get(filmStock))) return true;
        switch (filmStock) {
            case "fujifilm_provia_100f":
            case "fujifilm_velvia_100":
            case "kodak_ektachrome_100":
            case "kodak_kodachrome_64":
                return true;
            default:
                return false;
        }
    }

    /** The four black-and-white stocks the catalogue carries. Same list
     *  as MainActivity.isMonochromeStock. */
    public static boolean isMonochrome(String filmStock) {
        if (filmStock == null) return false;
        switch (filmStock) {
            case "kodak_tri_x_400":
            case "ilford_hp5_plus_400":
            case "kodak_tmax_100":
            case "fujifilm_neopan_acros_100_ii":
                return true;
            default:
                return false;
        }
    }

    /** A silver paper takes a silver film and nothing else; a colour
     *  paper takes a colour film. Same rule as MainActivity.paperFitsFilm. */
    public static boolean paperFitsFilm(String paper, boolean filmIsMonochrome) {
        if (PAPER_SCAN.equals(paper)) return true;
        return filmIsMonochrome == MONO_PAPER.equals(paper);
    }

    /** One line on what a paper does. Same strings as
     *  MainActivity.paperNote. */
    public static String paperNote(String id) {
        if (id == null) return null;
        switch (id) {
            case "kodak_portra_endura":  return "中性 · 黑位偏亮 · 人像常用";
            case "kodak_endura_premier": return "更亮 · 深黑 · 对比高";
            case "kodak_supra_endura":   return "中性 · 对比适中";
            case "kodak_ultra_endura":   return "中性偏冷 · 对比适中";
            case "kodak_ektacolor_edge": return "低饱和 · 柔和";
            case "fujifilm_crystal_archive_typeii": return "偏青 · 富士色调";
            case "ilford_multigrade_iv_rc": return "可变反差 · 高光留细节";
            case "kodak_2383":  return "偏暖 · 深黑 · 电影感";
            case "kodak_2393":  return "最深黑 · 高饱和";
            default: return null;
        }
    }

    /** The label a sheet shows for one catalogue entry. Same rules as
     *  MainActivity.readStocks: name, then the type suffix, then the
     *  cinema mark. */
    private static String stockLabel(String name, String type, String use, String id) {
        final StringBuilder label = new StringBuilder(name);
        if ("positive".equals(type)) label.append(" · 反转");
        else if (isMonochrome(id)) label.append(" · 黑白");
        else if ("negative".equals(type)) label.append(" · 负片");
        if ("cine".equals(use)) label.append(" · 电影");
        return label.toString();
    }

    private static void ensureCatalog(Context ctx) {
        synchronized (CATALOG_LOCK) {
            if (catalogLoaded) return;
            catalogLoaded = true;
            final List<Paper> papers = new ArrayList<>();
            final List<Preset> presets = new ArrayList<>();
            final Map<String, String> declared = new HashMap<>();
            final Map<String, String> types = new HashMap<>();
            try {
                final InputStream in = ctx.getAssets().open("resources/stock_catalog.json");
                final byte[] buf = new byte[in.available()];
                int off = 0, n;
                while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
                in.close();
                final org.json.JSONObject root = new org.json.JSONObject(
                        new String(buf, java.nio.charset.StandardCharsets.UTF_8));
                final org.json.JSONArray prints = root.optJSONArray("prints");
                if (prints != null) {
                    for (int i = 0; i < prints.length(); i++) {
                        final org.json.JSONObject o = prints.optJSONObject(i);
                        if (o == null) continue;
                        final String id = o.optString("id");
                        if (id.isEmpty()) continue;
                        papers.add(new Paper(id,
                                stockLabel(o.optString("name", id),
                                        o.optString("type", ""),
                                        o.optString("use", ""), id),
                                paperNote(id)));
                    }
                }
                final org.json.JSONArray films = root.optJSONArray("films");
                if (films != null) {
                    for (int i = 0; i < films.length(); i++) {
                        final org.json.JSONObject o = films.optJSONObject(i);
                        if (o == null) continue;
                        final String id = o.optString("id");
                        if (id.isEmpty()) continue;
                        types.put(id, o.optString("type", ""));
                        final String target = o.optString("targetPrint", "");
                        if (!target.isEmpty()) declared.put(id, target);
                        presets.add(new Preset(o.optString("name", id), id,
                                target.isEmpty() ? PAPER_SCAN : target));
                    }
                }
            } catch (Throwable ignored) {
                // The catalogue is an extracted asset; a missing or broken
                // one falls back to the known stocks below instead of
                // leaving the camera with no paper to pick.
            }
            if (papers.isEmpty()) {
                papers.add(new Paper("fujifilm_crystal_archive_typeii",
                        "Fujifilm Crystal Archive Type II · 负片",
                        paperNote("fujifilm_crystal_archive_typeii")));
                papers.add(new Paper("ilford_multigrade_iv_rc",
                        "Ilford Multigrade IV RC · 负片",
                        paperNote("ilford_multigrade_iv_rc")));
                papers.add(new Paper("kodak_ektacolor_edge",
                        "Kodak Ektacolor Edge · 负片",
                        paperNote("kodak_ektacolor_edge")));
                papers.add(new Paper("kodak_endura_premier",
                        "Kodak Professional Endura Premier · 负片",
                        paperNote("kodak_endura_premier")));
                papers.add(new Paper("kodak_portra_endura",
                        "Kodak Professional Portra Endura · 负片",
                        paperNote("kodak_portra_endura")));
                papers.add(new Paper("kodak_supra_endura",
                        "Kodak Professional Supra Endura · 负片",
                        paperNote("kodak_supra_endura")));
                papers.add(new Paper("kodak_ultra_endura",
                        "Kodak Professional Ultra Endura · 负片",
                        paperNote("kodak_ultra_endura")));
                papers.add(new Paper("kodak_2383",
                        "Kodak 2383 · 负片", paperNote("kodak_2383")));
                papers.add(new Paper("kodak_2393",
                        "Kodak 2393 · 负片", paperNote("kodak_2393")));
            }
            if (declared.isEmpty()) {
                declared.put("fujifilm_c200", "fujifilm_crystal_archive_typeii");
                declared.put("fujifilm_pro_400h", "fujifilm_crystal_archive_typeii");
                declared.put("fujifilm_xtra_400", "fujifilm_crystal_archive_typeii");
                declared.put("fujifilm_neopan_acros_100_ii", "ilford_multigrade_iv_rc");
                declared.put("ilford_hp5_plus_400", "ilford_multigrade_iv_rc");
                declared.put("kodak_tmax_100", "ilford_multigrade_iv_rc");
                declared.put("kodak_tri_x_400", "ilford_multigrade_iv_rc");
                declared.put("kodak_vision3_50d", "kodak_2383");
                declared.put("kodak_vision3_250d", "kodak_2383");
                declared.put("kodak_vision3_200t", "kodak_2383");
                declared.put("kodak_vision3_500t", "kodak_2383");
                declared.put("kodak_verita_200d", "kodak_2383");
                declared.put("cinestill_800t", "kodak_2383");
            }
            if (!presets.isEmpty()) {
                // Legacy: 2383/2393 are prints in the catalogue, but the
                // camera has offered them as films since Phase 2 and
                // stored selections may name them; keep them shootable.
                presets.add(new Preset("2383", "kodak_2383", DEFAULT_PAPER));
                presets.add(new Preset("2393", "kodak_2393", DEFAULT_PAPER));
                presetsCache = Collections.unmodifiableList(presets);
            }
            papersCache = Collections.unmodifiableList(papers);
            declaredCache = declared;
            typeCache = types;
        }
    }
}
