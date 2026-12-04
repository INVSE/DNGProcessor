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
    public static final int WHEEL_COUNT = 3;
    public static final int WHEEL_SHADOWS = 0;
    public static final int WHEEL_MIDTONES = 1;
    public static final int WHEEL_HIGHLIGHTS = 2;

    public int postProcess = POST_NATURAL;
    public int filmProfile;
    /** One of the {@link ChannelMix} presets; applied before the tone map. */
    public int channelMix;
    public final float[] saturationMap = new float[SATURATION_STEPS];
    public float satLimit = 0.95f;
    public int denoiseFactor = 100;
    public boolean lce;
    public final float[] wheelHue = new float[WHEEL_COUNT];
    public final float[] wheelSat = new float[WHEEL_COUNT];
    public final float[] wheelLum = new float[WHEEL_COUNT];

    public EditSettings() {
        Arrays.fill(saturationMap, 1f);
    }

    public EditSettings copy() {
        EditSettings copy = new EditSettings();
        copy.postProcess = postProcess;
        copy.filmProfile = filmProfile;
        copy.channelMix = channelMix;
        System.arraycopy(saturationMap, 0, copy.saturationMap, 0, SATURATION_STEPS);
        copy.satLimit = satLimit;
        copy.denoiseFactor = denoiseFactor;
        copy.lce = lce;
        System.arraycopy(wheelHue, 0, copy.wheelHue, 0, WHEEL_COUNT);
        System.arraycopy(wheelSat, 0, copy.wheelSat, 0, WHEEL_COUNT);
        System.arraycopy(wheelLum, 0, copy.wheelLum, 0, WHEEL_COUNT);
        return copy;
    }

    public boolean sameLook(EditSettings other) {
        if (other == null
                || postProcess != other.postProcess
                || filmProfile != other.filmProfile
                || channelMix != other.channelMix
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
        for (int i = 0; i < WHEEL_COUNT; i++) {
            if (Float.compare(wheelHue[i], other.wheelHue[i]) != 0
                    || Float.compare(wheelSat[i], other.wheelSat[i]) != 0
                    || Float.compare(wheelLum[i], other.wheelLum[i]) != 0) {
                return false;
            }
        }
        return true;
    }
}
