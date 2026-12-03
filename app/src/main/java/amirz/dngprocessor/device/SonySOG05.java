package amirz.dngprocessor.device;

import amirz.dngprocessor.params.ProcessParams;
import amirz.dngprocessor.params.SensorParams;

/**
 * Sony Xperia SOG05 (Android 13, Adreno 660).
 *
 * <p>The DNG AsShotNeutral is applied correctly, but the camera profile renders
 * midtone yellows warmer than a neutral raw conversion of the same file. This
 * small correction cools the neutral axis without touching the tone curve.
 */
public class SonySOG05 extends Generic {
    @Override
    public boolean isModel(String model) {
        return model != null && model.startsWith("SOG05");
    }

    @Override
    public void sensorCorrection(android.util.SparseArray<amirz.dngprocessor.parser.TIFFTag> tags,
                                 SensorParams sensor) {
        if (sensor.neutralColorPoint == null || sensor.neutralColorPoint.length < 3) {
            return;
        }
        // +2.5% blue gain, -0.5% red gain on the camera neutral.
        sensor.neutralColorPoint[0] *= 1.005f;
        sensor.neutralColorPoint[2] *= 0.975f;
    }

    @Override
    public void processCorrection(android.util.SparseArray<amirz.dngprocessor.parser.TIFFTag> tags,
                                  ProcessParams process) {
        // No process changes.
    }
}
