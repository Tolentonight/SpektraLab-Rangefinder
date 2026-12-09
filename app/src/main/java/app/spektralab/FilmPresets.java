package app.spektralab;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The film presets the camera page can switch between (Phase 2).
 *
 * <p>Every stock id here is a real film profile in the upstream engine repo
 * (engine/resources/profiles at 445e314, verified 2026-12-09): all 22 film
 * profiles, not a 6-item shortlist -- the camera is meant to use every
 * built-in engine-1 film, the same list the home strip draws from. The 6
 * print/paper profiles in that directory (Crystal Archive, Ektacolor Edge,
 * Endura Premier, Portra Endura, Supra Endura, Ultra Endura) are not films
 * and are not listed; the paper stays the same Portra Endura print stock
 * for all of them in this phase. Engine 1 only: a fotu: stock would be
 * rejected by FilmRenderService, so none is listed (the Fotufilm render
 * path is still to be wired).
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

    public static List<Preset> all() {
        return PRESETS;
    }

    public static Preset byFilm(String filmStock) {
        if (filmStock != null) {
            for (Preset p : PRESETS) {
                if (p.filmStock.equals(filmStock)) return p;
            }
        }
        return PRESETS.get(0);
    }

    /** The preset after the given one, wrapping around to the first. */
    public static Preset nextAfter(String filmStock) {
        for (int i = 0; i < PRESETS.size(); i++) {
            if (PRESETS.get(i).filmStock.equals(filmStock)) {
                return PRESETS.get((i + 1) % PRESETS.size());
            }
        }
        return PRESETS.get(0);
    }
}
