package amirz.dngprocessor.legacy.params;

import amirz.dngprocessor.legacy.GreenBalance;

public class ProcessParams {
    public float sharpenFactor;
    public float histFactor;

    public int denoiseFactor;
    /** G1/G2 balance: {@link GreenBalance#MODE_AUTO}, OFF or ON. */
    public int greenBalanceMode = GreenBalance.MODE_AUTO;
    /** Resample with the separable tent; false keeps the legacy point path. */
    public boolean resizeFiltered = true;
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
