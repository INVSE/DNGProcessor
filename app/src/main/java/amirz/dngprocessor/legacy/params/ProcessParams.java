package amirz.dngprocessor.legacy.params;

import amirz.dngprocessor.Preferences;

public class ProcessParams {
    public static ProcessParams getPreset(Preferences.PostProcessMode mode) {
        ProcessParams process = new ProcessParams();
        switch (mode) {
            case Disabled:
                process.sharpenFactor = 0f;
                process.histFactor = 0f;
                break;
            case Natural:
                process.sharpenFactor = 0.3f;
                process.histFactor = 0.25f;
                break;
            case Boosted:
                process.sharpenFactor = 0.45f;
                process.histFactor = 0.5f;
                break;
        }
        return process;
    }

    public float sharpenFactor;
    public float histFactor;

    public int denoiseFactor;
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

    private ProcessParams() {
    }
}
