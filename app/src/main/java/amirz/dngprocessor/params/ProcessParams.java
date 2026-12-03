package amirz.dngprocessor.params;

/**
 * Settings handed to the v5 renderer. The preset (sharpen/histogram) lives in
 * {@link amirz.dngprocessor.legacy.params.ProcessParams}; this class only carries
 * the user-tunable values the fork exposes.
 */
public class ProcessParams {
    public int denoiseFactor;
    public float[] saturationMap;
    public float satLimit;
    public boolean lce;

    /** Film look id shared with the output shader; 0 is off. */
    public int filmProfile;

    public ProcessParams() {
    }
}
