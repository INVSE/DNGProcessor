package amirz.dngprocessor.params;

import java.util.Arrays;

/**
 * User-tunable look parameters shared by the live preview and the final render.
 *
 * <p>All fields affect only the v5 output stage, so a preview can re-render them
 * from a cached intermediate without decoding the DNG again.</p>
 */
public final class EditSettings {
    /** Ordinals of {@link amirz.dngprocessor.Preferences.PostProcessMode}. */
    public static final int POST_DISABLED = 0;
    public static final int POST_NATURAL = 1;
    public static final int POST_BOOSTED = 2;

    public static final int SATURATION_STEPS = 8;

    public int postProcess = POST_NATURAL;
    public int filmProfile;
    public final float[] saturationMap = new float[SATURATION_STEPS];
    public float satLimit = 0.95f;
    public int denoiseFactor = 100;
    public boolean lce = true;

    public EditSettings() {
        Arrays.fill(saturationMap, 1f);
    }

    public EditSettings copy() {
        EditSettings copy = new EditSettings();
        copy.postProcess = postProcess;
        copy.filmProfile = filmProfile;
        System.arraycopy(saturationMap, 0, copy.saturationMap, 0, SATURATION_STEPS);
        copy.satLimit = satLimit;
        copy.denoiseFactor = denoiseFactor;
        copy.lce = lce;
        return copy;
    }

    public boolean sameLook(EditSettings other) {
        if (other == null
                || postProcess != other.postProcess
                || filmProfile != other.filmProfile
                || Float.compare(satLimit, other.satLimit) != 0
                || denoiseFactor != other.denoiseFactor
                || lce != other.lce) {
            return false;
        }
        for (int i = 0; i < SATURATION_STEPS; i++) {
            if (Float.compare(saturationMap[i], other.saturationMap[i]) != 0) {
                return false;
            }
        }
        return true;
    }
}
