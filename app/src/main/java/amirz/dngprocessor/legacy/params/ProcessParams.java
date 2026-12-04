package amirz.dngprocessor.legacy.params;

public class ProcessParams {
    public float sharpenFactor;
    public float histFactor;

    public int denoiseFactor;
    /**
     * 0 = v5 denoiser, 1 = experimental soft-weighted NR in the output shader.
     * Default 0 keeps the reference path pixel-identical.
     */
    public int nrMode;
    /** Soft-weight widths in sigma units for the enhanced NR. */
    public float nrKc = 1.75f;
    public float nrKy = 1.25f;
    public float[] saturationMap;
    public float satLimit;
    public boolean lce;
    /** Film look id shared with the output shader; 0 is off. */
    public int filmProfile;
    /** Capture One-style color balance wheels: shadows, midtones, highlights. */
    public float[] wheelHue = new float[3];
    public float[] wheelSat = new float[3];
    public float[] wheelLum = new float[3];
    /**
     * Row-major 3x3 mix applied to linear sRGB before the saturation map.
     * Identity by default, so the v5 reference path is unchanged.
     */
    public float[] channelMatrix = {
            1f, 0f, 0f,
            0f, 1f, 0f,
            0f, 0f, 1f
    };
    public boolean channelMixEnabled;

    public ProcessParams() {
    }
}
