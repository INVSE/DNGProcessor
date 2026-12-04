package amirz.dngprocessor.params;

import java.util.Arrays;

/**
 * Complete look snapshots for the darkroom strip. A look sets every user-facing
 * parameter at once, so the starting point is always coherent. Editing any
 * control afterwards simply stops matching every preset and the UI shows
 * Custom; there is no hidden "selected preset" state to drift.
 */
public final class Looks {
    public static final int NATURAL = 0;
    public static final int PORTRA_DAYLIGHT = 1;
    public static final int VELVIA_LANDSCAPE = 2;
    public static final int HP5 = 3;
    public static final int AEROCHROME = 4;
    public static final int IR_BW = 5;
    public static final int TEAL_ORANGE = 6;
    public static final int COUNT = 7;

    private static final float[] NEUTRAL_SAT = {
            1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f
    };

    private static final float[] PORTRA_SAT = {
            1.06f, 0.98f, 0.92f, 0.88f, 0.94f, 0.98f, 1.00f, 1.04f
    };

    private static final float[] VELVIA_SAT = {
            1.04f, 1.04f, 1.18f, 1.22f, 1.12f, 1.02f, 0.96f, 0.92f
    };

    private static final float[] TEAL_ORANGE_SAT = {
            1.14f, 1.08f, 0.78f, 1.08f, 1.18f, 1.10f, 0.92f, 0.86f
    };

    private Looks() {
    }

    public static void apply(int look, EditSettings s) {
        reset(s);
        switch (look) {
            case PORTRA_DAYLIGHT:
                s.base = Base.PORTRA;
                setSat(s, PORTRA_SAT);
                wheel(s, EditSettings.WHEEL_SHADOWS, 215f, 0.08f, 0.02f);
                wheel(s, EditSettings.WHEEL_MIDTONES, 35f, 0.05f, 0.02f);
                wheel(s, EditSettings.WHEEL_HIGHLIGHTS, 45f, 0.10f, 0.04f);
                break;
            case VELVIA_LANDSCAPE:
                s.base = Base.VELVIA;
                s.punch = Punch.STRONG;
                setSat(s, VELVIA_SAT);
                wheel(s, EditSettings.WHEEL_SHADOWS, 215f, 0.12f, -0.03f);
                wheel(s, EditSettings.WHEEL_HIGHLIGHTS, 40f, 0.08f, 0.02f);
                break;
            case HP5:
                s.base = Base.HP5;
                break;
            case AEROCHROME:
                s.base = Base.AEROCHROME;
                wheel(s, EditSettings.WHEEL_SHADOWS, 200f, 0.12f, -0.02f);
                break;
            case IR_BW:
                s.base = Base.IR_MONO;
                break;
            case TEAL_ORANGE:
                s.punch = Punch.STRONG;
                setSat(s, TEAL_ORANGE_SAT);
                wheel(s, EditSettings.WHEEL_SHADOWS, 195f, 0.22f, -0.04f);
                wheel(s, EditSettings.WHEEL_MIDTONES, 30f, 0.06f, 0f);
                wheel(s, EditSettings.WHEEL_HIGHLIGHTS, 40f, 0.14f, 0.04f);
                break;
            case NATURAL:
            default:
                break;
        }
    }

    /**
     * Returns the preset id matching this settings object, or -1 for Custom.
     */
    public static int match(EditSettings settings) {
        EditSettings expected = new EditSettings();
        for (int look = 0; look < COUNT; look++) {
            apply(look, expected);
            if (expected.sameLook(settings)) {
                return look;
            }
        }
        return -1;
    }

    private static void reset(EditSettings s) {
        s.base = Base.NONE;
        s.punch = Punch.STANDARD;
        s.satLimit = 0.95f;
        s.denoiseFactor = 100;
        System.arraycopy(NEUTRAL_SAT, 0, s.saturationMap, 0, NEUTRAL_SAT.length);
        Arrays.fill(s.wheelHue, 0f);
        Arrays.fill(s.wheelSat, 0f);
        Arrays.fill(s.wheelLum, 0f);
    }

    private static void setSat(EditSettings s, float[] values) {
        System.arraycopy(values, 0, s.saturationMap, 0, values.length);
    }

    private static void wheel(EditSettings s, int index, float hue, float sat, float lum) {
        s.wheelHue[index] = hue;
        s.wheelSat[index] = sat;
        s.wheelLum[index] = lum;
    }
}
