package amirz.dngprocessor.params;

/**
 * One macro for local detail and contrast. It replaces the old
 * Natural/Boosted preset and the separate LCE switch, which both changed the
 * same sharpen and histogram values. LCE stays off in every step; the shader
 * uniform is kept for v5 parity but no look turns it on.
 */
public final class Punch {
    public static final int OFF = 0;
    public static final int SOFT = 1;
    public static final int STANDARD = 2;
    public static final int STRONG = 3;
    public static final int COUNT = 4;

    private static final float[] SHARPEN = {0f, 0.20f, 0.30f, 0.45f};
    private static final float[] HISTOGRAM = {0f, 0.15f, 0.25f, 0.50f};

    private Punch() {
    }

    public static float sharpen(int punch) {
        return SHARPEN[clamp(punch)];
    }

    public static float histogram(int punch) {
        return HISTOGRAM[clamp(punch)];
    }

    public static boolean lce(int punch) {
        return false;
    }

    /**
     * Maps the legacy post-processing mode onto the macro. LCE is deliberately
     * ignored: it was an extra switch on top of the same values.
     */
    public static int fromLegacy(int postProcessOrdinal, boolean lce) {
        if (postProcessOrdinal <= 0) {
            return OFF;
        }
        return postProcessOrdinal >= 2 ? STRONG : STANDARD;
    }

    private static int clamp(int punch) {
        return Math.max(0, Math.min(COUNT - 1, punch));
    }
}
