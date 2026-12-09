package app.spektralab;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Phase 3 (polish): the camera skin system (CameraSkinSystem), translated
 * from the HTML/CSS prototype (SpektraLab_Tactile_Camera_UI_Prototype).
 *
 * <p>Two layers, both decoupled from capture and from the film-roll state
 * machine -- a skin only changes how the camera page looks and feels:
 *
 * <ul>
 *   <li>ColorTheme: the palette. Four presets: Haze, Forest, Leica-Classic,
 *       Kodak-Gold. The variable names and the Forest / Leica-Classic /
 *       Kodak-Gold values are the prototype's CSS variables verbatim
 *       (body[data-theme="forest"|"leica"|"kodak"]).</li>
 *   <li>HardwareChassis: the hardware form. Two presets: Capsule (wide
 *       capsule shutter, deck columns 74 / 1fr / 82) and ToyDial (68x68
 *       round shutter, deck columns 76 / 76 / 84).</li>
 * </ul>
 *
 * <p>Haze is the prototype's default theme (body data-theme="haze"), but
 * the prototype file does not define its CSS variables -- only the theme
 * chip swatch (#7C818F body + #F28CE0 pink) and the reference images
 * (slate-grey + bright pink + bright-yellow labels) pin it down. The Haze
 * values below are derived from those two anchors, following the other
 * three themes' patterns (surface lighter than body, well darker than
 * body, accent-secondary = the label colour). This is a derivation, not a
 * verbatim copy.
 *
 * <p>Style: Teenage Engineering industrial / tactile neo-skeuomorphism.
 * The prototype's rule is "no heavy outlines": layers are separated by
 * base-colour contrast, a 1px translucent light hairline (border), a hard
 * offset shadow in a darker body shade (shadowSolid, the "0 5px 0" ledge),
 * a soft blurred shadow (shadowSoft), and an inner recess (recessDark /
 * recessLight). There is no dark groove stroke anywhere.
 *
 * <p>Persistence: SharedPreferences "camera_skin", keys "theme" and
 * "chassis" (enum names). Defaults are Haze + Capsule, matching the
 * prototype's default body attributes.
 */
public final class CameraSkin {

    private static final String PREFS = "camera_skin";
    private static final String KEY_THEME = "theme";
    private static final String KEY_CHASSIS = "chassis";

    /** Colour themes, one tap to switch. */
    public enum Theme {
        /** Matte slate-grey body + bright-pink shutter + bright-yellow
         *  labels (prototype default, reference images 1/2). */
        HAZE,
        /** Dark-green toy body + cream shutter + orange-red accent +
         *  cobalt dial (prototype forest, reference image 3). */
        FOREST,
        /** Matte black-silver rangefinder + classic red accent. */
        LEICA_CLASSIC,
        /** Charcoal body + Kodak-gold accent keys. */
        KODAK_GOLD
    }

    /** Hardware moulds: the same layout, a different physical form. */
    public enum Chassis {
        /** Modular capsule synthesiser: wide capsule shutter, deck
         *  columns 74 / 1fr / 82 (prototype default). */
        CAPSULE,
        /** 3D toy dial machine: 68x68 round shutter, deck columns
         *  76 / 76 / 84. */
        TOY_DIAL
    }

    public final Theme theme;
    public final Chassis chassis;

    /** Page background / hardware body (--chassis-bg). */
    public final int body;
    /** Raised hardware surface, e.g. buttons (--chassis-surface). */
    public final int surface;
    /** Recessed well, e.g. engine track, dial well, settings rows
     *  (--chassis-well). */
    public final int well;
    /** 1px translucent light hairline, the only "border" allowed
     *  (--chassis-border). Never a dark heavy outline. */
    public final int border;
    /** Dark shade used for the pressed-state 1px ledge
     *  (--chassis-groove). */
    public final int groove;
    /** Text on the body (--text-primary). */
    public final int text;
    /** Secondary text (--text-secondary). */
    public final int textDim;
    /** Text on a dark pill/badge (--text-on-dark). */
    public final int textOnDark;
    /** The accent colour: shutter gradient top, engine thumb, selected
     *  chips, hw-switch "on" (--accent-primary). */
    public final int accent;
    /** The accent gradient bottom (--accent-primary-deep). */
    public final int accentDeep;
    /** The second accent: EV reticle/caret, EV readout, selected ring,
     *  "点此剪片" (--accent-secondary). */
    public final int accentSecondary;
    /** Danger / destructive accent (--accent-danger). */
    public final int danger;
    /** Text on the shutter (--shutter-text). */
    public final int shutterText;
    /** EV dial cylinder gradient (--dial-surface-start/mid/end). */
    public final int dialStart;
    public final int dialMid;
    public final int dialEnd;
    /** EV dial tick colour (--dial-tick). */
    public final int dialTick;
    /** Hard offset shadow colour ("0 5px 0" ledge, the dark body shade). */
    public final int shadowSolid;
    /** Soft blurred shadow colour ("0 10px 18px rgba(...)"). */
    public final int shadowSoft;
    /** Soft blurred shadow for small elements ("0 6px 10px rgba(...)"). */
    public final int shadowSoftSm;
    /** Inner recess dark ("inset 0 2px 5px rgba(...)"). */
    public final int recessDark;
    /** Inner recess bottom highlight ("inset 0 -1px 0 rgba(...)"). */
    public final int recessLight;
    /** Viewfinder grid lines (white, translucent). */
    public final int gridLine;
    /** Level line and angle badge (amber, prototype uses amber-400). */
    public final int levelLine;
    /** Level angle badge text (amber-300). */
    public final int levelText;

    private CameraSkin(Theme theme, Chassis chassis, int body, int surface,
                       int well, int border, int groove, int text,
                       int textDim, int textOnDark, int accent,
                       int accentDeep, int accentSecondary, int danger,
                       int shutterText, int dialStart, int dialMid,
                       int dialEnd, int dialTick, int shadowSolid,
                       int shadowSoft, int shadowSoftSm, int recessDark,
                       int recessLight, int gridLine, int levelLine,
                       int levelText) {
        this.theme = theme;
        this.chassis = chassis;
        this.body = body;
        this.surface = surface;
        this.well = well;
        this.border = border;
        this.groove = groove;
        this.text = text;
        this.textDim = textDim;
        this.textOnDark = textOnDark;
        this.accent = accent;
        this.accentDeep = accentDeep;
        this.accentSecondary = accentSecondary;
        this.danger = danger;
        this.shutterText = shutterText;
        this.dialStart = dialStart;
        this.dialMid = dialMid;
        this.dialEnd = dialEnd;
        this.dialTick = dialTick;
        this.shadowSolid = shadowSolid;
        this.shadowSoft = shadowSoft;
        this.shadowSoftSm = shadowSoftSm;
        this.recessDark = recessDark;
        this.recessLight = recessLight;
        this.gridLine = gridLine;
        this.levelLine = levelLine;
        this.levelText = levelText;
    }

    /** The shutter is a 68x68 round disc on the toy chassis, a wide
     *  capsule on the capsule chassis. */
    public boolean shutterIsCircle() {
        return chassis == Chassis.TOY_DIAL;
    }

    /** Bottom-deck left window width, in dp (prototype: 74 capsule,
     *  76 toy-dial). */
    public float deckLeftDp() {
        return chassis == Chassis.TOY_DIAL ? 76f : 74f;
    }

    /** Bottom-deck right window width, in dp (prototype: 82 capsule,
     *  84 toy-dial). */
    public float deckRightDp() {
        return chassis == Chassis.TOY_DIAL ? 84f : 82f;
    }

    /** Bottom-deck height, in dp (prototype: 62 capsule; the toy-dial
     *  shutter is a 68 disc, so the deck grows to 68 there -- a 68 disc
     *  in a 62 deck would be clipped 3dp top and bottom). */
    public float deckHeightDp() {
        return chassis == Chassis.TOY_DIAL ? 68f : 62f;
    }

    /** Toy-dial shutter disc size, in dp (prototype: 68). */
    public float toyShutterDp() {
        return 68f;
    }

    public static CameraSkin of(Theme theme, Chassis chassis) {
        switch (theme) {
            case FOREST:
                // Prototype body[data-theme="forest"], verbatim.
                return new CameraSkin(theme, chassis,
                        0xFF3D664B, 0xFF4A7759, 0xFF2E4F39,
                        0x38F4F8EE, 0x570E1D13,
                        0xFFF3F6EE, 0xC2F3F6EE, 0xFFF7FAF2,
                        0xFFF3D999, 0xFFD9B96E, 0xFFF25C2A, 0xFFFF5C2A,
                        0xFF272214,
                        0xFF4B7BA3, 0xFF6396C2, 0xFF3A6387, 0x57FFFFFF,
                        0xFF243E2D, 0x570A160E, 0x420A160E,
                        0x6B0A160E, 0x2EFFFFFF,
                        0x8CFFFFFF, 0xFFFBBF24, 0xFFFCD34D);
            case LEICA_CLASSIC:
                // Prototype body[data-theme="leica"], verbatim.
                return new CameraSkin(theme, chassis,
                        0xFF32353B, 0xFF41454D, 0xFF23252A,
                        0x2EFFFFFF, 0x6B08090C,
                        0xFFECEEF2, 0xB3ECEEF2, 0xFFF5F7FA,
                        0xFFD83A2E, 0xFFAC261C, 0xFFD4D8DF, 0xFFE23D30,
                        0xFFFFF8F7,
                        0xFF484C54, 0xFF636873, 0xFF383B42, 0x40FFFFFF,
                        0xFF1B1D21, 0x6B050608, 0x57050608,
                        0x80050608, 0x24FFFFFF,
                        0x8CFFFFFF, 0xFFFBBF24, 0xFFFCD34D);
            case KODAK_GOLD:
                // Prototype body[data-theme="kodak"], verbatim.
                return new CameraSkin(theme, chassis,
                        0xFF3A3835, 0xFF4A4743, 0xFF282624,
                        0x33FFEBB9, 0x610E0C0A,
                        0xFFF6F1E7, 0xB8F6F1E7, 0xFFFAF6EE,
                        0xFFF5B818, 0xFFCF9504, 0xFFE34224, 0xFFE34224,
                        0xFF221905,
                        0xFF4F4B45, 0xFF6A655D, 0xFF3C3935, 0x47FFECBA,
                        0xFF1E1C1A, 0x660A0908, 0x520A0908,
                        0x750A0908, 0x29FFECBA,
                        0x8CFFFFFF, 0xFFFBBF24, 0xFFFCD34D);
            case HAZE:
            default:
                // Haze is the prototype's default theme, but the prototype
                // file defines no haze variables. Derived from the theme
                // chip swatch (#7C818F body + #F28CE0 pink) and the
                // reference images (bright-yellow labels), following the
                // other themes' patterns.
                return new CameraSkin(theme, chassis,
                        0xFF7C818F, 0xFF8A8F98, 0xFF5E636D,
                        0x2EFFFFFF, 0x611E2026,
                        0xFFF4F5F7, 0xB8F4F5F7, 0xFFFFFFFF,
                        0xFFF28CE0, 0xFFD96BBF, 0xFFFFD23F, 0xFFFF5C5C,
                        0xFF33202A,
                        0xFF6E7480, 0xFF878C99, 0xFF565B66, 0x4DFFFFFF,
                        0xFF4A4E57, 0x57141C24, 0x42141C24,
                        0x73282A30, 0x29FFFFFF,
                        0x8CFFFFFF, 0xFFFBBF24, 0xFFFCD34D);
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

    /** Short Chinese label for a theme, for the settings sheet. */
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

    /** Short Chinese label for a chassis, for the settings sheet. */
    public static String chassisLabel(Chassis chassis) {
        return chassis == Chassis.TOY_DIAL ? "玩具" : "胶囊";
    }
}
