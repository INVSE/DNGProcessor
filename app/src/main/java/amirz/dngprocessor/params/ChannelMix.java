package amirz.dngprocessor.params;

/**
 * Linear-light channel mixer presets for the v5 output stage.
 *
 * <p>The matrices are row-major and are applied to linear sRGB before the hue
 * saturation map and the tone map. Every row sums to one so a neutral pixel
 * stays neutral; negative coefficients are allowed and clamp to zero after the
 * mix. This is the base for film-like spectral responses: Aerochrome pushes
 * foliage into the red channel and keeps the sky cyan, while the infrared
 * presets approximate a B&amp;W IR filter pack. A new look only needs another
 * matrix here.</p>
 */
public final class ChannelMix {
    public static final int OFF = 0;
    public static final int AEROCHROME = 1;
    public static final int IR_COLOR = 2;
    public static final int IR_MONO = 3;
    public static final int PRESET_COUNT = 4;

    private static final float[] IDENTITY = {
            1f, 0f, 0f,
            0f, 1f, 0f,
            0f, 0f, 1f
    };

    /**
     * Kodak EIR-like false colour: green foliage becomes red, blue sky becomes
     * cyan, and neutrals are preserved. The 0.55/0.45 split in the green row
     * keeps red objects from turning pure black.
     */
    private static final float[] AEROCHROME_MATRIX = {
            0f, 1f, 0f,
            0.55f, 0f, 0.45f,
            0f, 0f, 1f
    };

    /**
     * Milder infrared false colour: warm foliage, cyan sky and a preserved
     * neutral axis. Useful when Aerochrome is too graphic for the scene.
     */
    private static final float[] IR_COLOR_MATRIX = {
            0.15f, 0.85f, 0f,
            0.15f, 0.15f, 0.70f,
            0f, 0.15f, 0.85f
    };

    /**
     * Panchromatic IR approximation: foliage is bright, blue sky is nearly
     * black. All three rows are equal, so the result is monochrome and the film
     * profiles and colour wheels can tone it afterwards.
     */
    private static final float[] IR_MONO_MATRIX = {
            0.35f, 0.75f, -0.10f,
            0.35f, 0.75f, -0.10f,
            0.35f, 0.75f, -0.10f
    };

    private ChannelMix() {
    }

    /**
     * Returns a fresh row-major copy of the matrix for {@code preset}. Unknown
     * ids fall back to the identity matrix, so a stale preference cannot break
     * a conversion.
     */
    public static float[] matrixFor(int preset) {
        switch (preset) {
            case AEROCHROME:
                return AEROCHROME_MATRIX.clone();
            case IR_COLOR:
                return IR_COLOR_MATRIX.clone();
            case IR_MONO:
                return IR_MONO_MATRIX.clone();
            default:
                return IDENTITY.clone();
        }
    }
}
