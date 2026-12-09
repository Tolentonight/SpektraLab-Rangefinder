package app.spektralab;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Phase 3: the camera skin system (CameraSkinSystem).
 *
 * <p>Two layers, both decoupled from capture and from the film-roll state
 * machine -- a skin only changes how the camera page looks and feels:
 *
 * <ul>
 *   <li>ColorTheme: the palette (body, panels, accent shutter, labels,
 *       dial, toggles, text). Four presets: Haze, Forest, Leica-Classic,
 *       Kodak-Gold.</li>
 *   <li>HardwareChassis: the hardware form (shutter shape, dial tooth
 *       style, corner radius). Two presets: Capsule (modular capsule
 *       synthesiser, ref images 1/2) and ToyDial (3D toy dial machine,
 *       ref image 3).</li>
 * </ul>
 *
 * <p>Style: Teenage Engineering industrial / tactile neo-skeuomorphism --
 * matte hardware body, high-saturation accent blocks, clear micro-groove
 * boundaries, 2.5D highlight/shadow. Everything is drawn with plain Canvas
 * gradients and strokes (no 3D engine, no Compose), so the page holds 60fps
 * on an 8 GB device.
 *
 * <p>Persistence: SharedPreferences "camera_skin", keys "theme" and
 * "chassis" (enum names). Defaults are Haze + Capsule, matching reference
 * images 1/2.
 */
public final class CameraSkin {

    private static final String PREFS = "camera_skin";
    private static final String KEY_THEME = "theme";
    private static final String KEY_CHASSIS = "chassis";

    /** Colour themes, one tap to switch. */
    public enum Theme {
        /** Matte slate-grey body + bright-pink shutter + bright-yellow
         *  labels (reference images 1/2). */
        HAZE,
        /** Dark-green toy body + cream-yellow round shutter + orange-red
         *  toggle + blue dial (reference image 3). */
        FOREST,
        /** Matte black-silver rangefinder + classic red accent. */
        LEICA_CLASSIC,
        /** Charcoal body + Kodak-gold accent keys. */
        KODAK_GOLD
    }

    /** Hardware moulds: the same layout, a different physical form. */
    public enum Chassis {
        /** Modular capsule synthesiser: big capsule shutter + horizontal
         *  fine-tooth scale dial (reference images 1/2). */
        CAPSULE,
        /** 3D toy dial machine: big round physical shutter + chunky
         *  toothed dial + toggle (reference image 3). */
        TOY_DIAL
    }

    public final Theme theme;
    public final Chassis chassis;

    /** Page background / hardware body. */
    public final int body;
    public final int bodyDark;
    public final int bodyLight;
    /** Bottom deck and settings panel. */
    public final int panel;
    public final int panelDark;
    /** Micro-groove / divider lines. */
    public final int groove;
    /** Text on the body. */
    public final int text;
    public final int textDim;
    /** The accent colour: toggle thumbs, selected chips, highlights. */
    public final int accent;
    public final int accentDark;
    public final int accentText;
    /** Small tag labels (film codes, EV readout). */
    public final int label;
    /** The EV dial cylinder and its teeth. */
    public final int dial;
    public final int dialStripe;
    /** Toggle tracks and thumbs. */
    public final int toggleTrack;
    public final int toggleThumb;
    /** The physical shutter button. */
    public final int shutter;
    public final int shutterDark;
    public final int shutterLight;
    public final int shutterText;
    /** Viewfinder guides and the level line. */
    public final int gridLine;
    public final int levelLine;
    public final int levelOk;

    private CameraSkin(Theme theme, Chassis chassis, int body, int bodyDark,
                       int bodyLight, int panel, int panelDark, int groove,
                       int text, int textDim, int accent, int accentDark,
                       int accentText, int label, int dial, int dialStripe,
                       int toggleTrack, int toggleThumb, int shutter,
                       int shutterDark, int shutterLight, int shutterText,
                       int gridLine, int levelLine, int levelOk) {
        this.theme = theme;
        this.chassis = chassis;
        this.body = body;
        this.bodyDark = bodyDark;
        this.bodyLight = bodyLight;
        this.panel = panel;
        this.panelDark = panelDark;
        this.groove = groove;
        this.text = text;
        this.textDim = textDim;
        this.accent = accent;
        this.accentDark = accentDark;
        this.accentText = accentText;
        this.label = label;
        this.dial = dial;
        this.dialStripe = dialStripe;
        this.toggleTrack = toggleTrack;
        this.toggleThumb = toggleThumb;
        this.shutter = shutter;
        this.shutterDark = shutterDark;
        this.shutterLight = shutterLight;
        this.shutterText = shutterText;
        this.gridLine = gridLine;
        this.levelLine = levelLine;
        this.levelOk = levelOk;
    }

    /** The shutter is a big round button on the toy chassis, a capsule on
     *  the capsule chassis. */
    public boolean shutterIsCircle() {
        return chassis == Chassis.TOY_DIAL;
    }

    /** The toy chassis draws chunky gear teeth; the capsule chassis draws
     *  fine teeth. */
    public boolean dialTeethChunky() {
        return chassis == Chassis.TOY_DIAL;
    }

    /** Corner radius of hardware cards, in dp. */
    public float cardRadiusDp() {
        return chassis == Chassis.TOY_DIAL ? 12f : 18f;
    }

    public static CameraSkin of(Theme theme, Chassis chassis) {
        switch (theme) {
            case FOREST:
                return new CameraSkin(theme, chassis,
                        0xFF3E6B3A, 0xFF2E5229, 0xFF4F7D47,
                        0xFF35592F, 0xFF2A4726, 0xFF24401F,
                        0xFFFFFFFF, 0xFFD8E6D5,
                        0xFFE85D2F, 0xFFC74A22, 0xFFFFFFFF,
                        0xFFF2E3B6,
                        0xFF5B8DEF, 0xFF9DBEF5,
                        0xFF2E5229, 0xFFE85D2F,
                        0xFFF2E3B6, 0xFFD9C48F, 0xFFFFF6DC, 0xFF3E6B3A,
                        0x99FFFFFF, 0xFFFFFFFF, 0xFF7BE495);
            case LEICA_CLASSIC:
                return new CameraSkin(theme, chassis,
                        0xFF1B1B1D, 0xFF101012, 0xFF2C2C30,
                        0xFF232326, 0xFF17171A, 0xFF0C0C0E,
                        0xFFFFFFFF, 0xFFC9C9CE,
                        0xFFE30613, 0xFFB3050F, 0xFFFFFFFF,
                        0xFFC8C8CC,
                        0xFF2C2C30, 0xFF8A8A90,
                        0xFF101012, 0xFFE30613,
                        0xFFD8D8DC, 0xFF9A9AA0, 0xFFFFFFFF, 0xFF1B1B1D,
                        0x99FFFFFF, 0xFFFFFFFF, 0xFF3DDC84);
            case KODAK_GOLD:
                return new CameraSkin(theme, chassis,
                        0xFF232323, 0xFF141414, 0xFF333333,
                        0xFF1D1D1D, 0xFF121212, 0xFF0A0A0A,
                        0xFFFFFFFF, 0xFFD0D0D0,
                        0xFFFFD200, 0xFFD9B200, 0xFF232323,
                        0xFFFFD200,
                        0xFF333333, 0xFF8A8A8A,
                        0xFF141414, 0xFFFFD200,
                        0xFFFFD200, 0xFFD9B200, 0xFFFFE666, 0xFF232323,
                        0x99FFFFFF, 0xFFFFFFFF, 0xFF3DDC84);
            case HAZE:
            default:
                return new CameraSkin(theme, chassis,
                        0xFF8A8F98, 0xFF6E737C, 0xFFA9AEB7,
                        0xFF7C818B, 0xFF676C75, 0xFF5A5F68,
                        0xFFFFFFFF, 0xFFD5D8DD,
                        0xFFE87BC0, 0xFFC95A9E, 0xFFFFFFFF,
                        0xFFFFD23F,
                        0xFF5A5F68, 0xFF9AA0AA,
                        0xFF6E737C, 0xFFE87BC0,
                        0xFFE87BC0, 0xFFC95A9E, 0xFFF4A9D4, 0xFFFFFFFF,
                        0x99FFFFFF, 0xFFFFFFFF, 0xFF3DDC84);
        }
    }

    public static CameraSkin load(Context context) {
        final SharedPreferences p =
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Theme theme = Theme.HAZE;
        Chassis chassis = Chassis.CAPSULE;
        try {
            theme = Theme.valueOf(p.getString(KEY_THEME, Theme.HAZE.name()));
        } catch (Throwable ignored) {
        }
        try {
            chassis = Chassis.valueOf(
                    p.getString(KEY_CHASSIS, Chassis.CAPSULE.name()));
        } catch (Throwable ignored) {
        }
        return of(theme, chassis);
    }

    public void save(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_THEME, theme.name())
                .putString(KEY_CHASSIS, chassis.name())
                .apply();
    }

    /** Short Chinese label for a theme, for the settings panel. */
    public static String themeLabel(Theme theme) {
        switch (theme) {
            case FOREST:
                return "墨绿";
            case LEICA_CLASSIC:
                return "黑银";
            case KODAK_GOLD:
                return "柯达";
            case HAZE:
            default:
                return "雾霾";
        }
    }

    /** Short Chinese label for a chassis, for the settings panel. */
    public static String chassisLabel(Chassis chassis) {
        return chassis == Chassis.TOY_DIAL ? "玩具" : "胶囊";
    }
}
