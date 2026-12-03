package amirz.dngprocessor.params;

import org.junit.Test;

import amirz.dngprocessor.Preferences;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;

public class ProcessParamsTest {
    @Test
    public void disabledPresetTurnsOffSharpenAndHistogram() {
        ProcessParams params = ProcessParams.getPreset(Preferences.PostProcessMode.Disabled);
        assertEquals(0f, params.sharpenFactor, 0f);
        assertEquals(0f, params.histFactor, 0f);
        assertArrayEquals(new float[] { 0f, 1f }, params.adaptiveSaturation, 0f);
    }

    @Test
    public void naturalPresetMatchesDocumentedValues() {
        ProcessParams params = ProcessParams.getPreset(Preferences.PostProcessMode.Natural);
        assertEquals(0.25f, params.sharpenFactor, 0f);
        assertEquals(0.6f, params.histFactor, 0f);
        assertArrayEquals(new float[] { 2.5f, 4f }, params.adaptiveSaturation, 0f);
    }

    @Test
    public void boostedPresetMatchesDocumentedValues() {
        ProcessParams params = ProcessParams.getPreset(Preferences.PostProcessMode.Boosted);
        assertEquals(0.35f, params.sharpenFactor, 0f);
        assertEquals(1f, params.histFactor, 0f);
        assertArrayEquals(new float[] { 3f, 2f }, params.adaptiveSaturation, 0f);
    }

    @Test
    public void freshParamsHavePipelineFlagsOff() {
        ProcessParams params = ProcessParams.getPreset(Preferences.PostProcessMode.Natural);
        assertEquals(0, params.denoiseFactor);
        assertEquals(0f, params.satLimit, 0f);
        assertFalse(params.exposeFuse);
        assertFalse(params.lce);
        assertFalse(params.ahe);
        assertNotSame(params, ProcessParams.getPreset(Preferences.PostProcessMode.Natural));
    }
}
