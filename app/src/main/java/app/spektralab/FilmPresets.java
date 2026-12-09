package app.spektralab;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The film presets the camera page can switch between (Phase 2).
 *
 * <p>Every stock id here is a real profile in the upstream engine repo
 * (engine/resources/profiles at 445e314, verified 2026-12-09). The paper is
 * the same Portra Endura print stock for all of them in this phase -- the
 * visible "filter" is the film; the paper is not varied yet. Engine 1 only:
 * a fotu: stock would be rejected by FilmRenderService, so none is listed.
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
        list.add(new Preset("Ektar 100", "kodak_ektar_100", "kodak_portra_endura"));
        list.add(new Preset("Gold 200", "kodak_gold_200", "kodak_portra_endura"));
        list.add(new Preset("C200", "fujifilm_c200", "kodak_portra_endura"));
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
