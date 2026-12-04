package amirz.dngprocessor.params;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

/**
 * The channel mixer is the base for Aerochrome and infrared looks. These tests
 * pin the properties the shader relies on: neutral preservation, the direction
 * of the false-colour mapping, and a safe fallback for unknown ids.
 */
public class ChannelMixTest {
    private static final float EPS = 1.0e-6f;

    @Test
    public void identityForOffAndUnknownIds() {
        float[] identity = {1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f};
        assertArrayEquals(identity, ChannelMix.matrixFor(ChannelMix.OFF), EPS);
        assertArrayEquals(identity, ChannelMix.matrixFor(-1), EPS);
        assertArrayEquals(identity, ChannelMix.matrixFor(99), EPS);
    }

    @Test
    public void everyPresetPreservesNeutrals() {
        for (int preset = 0; preset < ChannelMix.PRESET_COUNT; preset++) {
            float[] m = ChannelMix.matrixFor(preset);
            for (int row = 0; row < 3; row++) {
                float sum = m[row * 3] + m[row * 3 + 1] + m[row * 3 + 2];
                assertEquals("preset " + preset + " row " + row, 1f, sum, EPS);
            }
        }
    }

    @Test
    public void aerochromePushesFoliageRedAndSkyCyan() {
        float[] m = ChannelMix.matrixFor(ChannelMix.AEROCHROME);

        float[] foliage = mix(m, 0.05f, 0.85f, 0.10f);
        assertEquals(0.85f, foliage[0], EPS);
        assertEquals(0.0725f, foliage[1], 1.0e-5f);
        assertEquals(0.10f, foliage[2], EPS);

        float[] sky = mix(m, 0.05f, 0.15f, 0.80f);
        assertEquals(0.15f, sky[0], EPS);
        assertEquals(0.3875f, sky[1], 1.0e-5f);
        assertEquals(0.80f, sky[2], EPS);
    }

    @Test
    public void infraredMonoTurnsFoliageBrightAndSkyDark() {
        float[] m = ChannelMix.matrixFor(ChannelMix.IR_MONO);

        float[] foliage = mix(m, 0f, 1f, 0f);
        float[] sky = mix(m, 0f, 0f, 1f);

        // All three channels are equal: the result is monochrome.
        assertEquals(foliage[0], foliage[1], EPS);
        assertEquals(foliage[1], foliage[2], EPS);
        assertEquals(sky[0], sky[2], EPS);
        // The shader clamps the negative sky result to black.
        assertEquals(0.75f, foliage[0], 1.0e-5f);
        assertEquals(-0.10f, sky[0], 1.0e-5f);
    }

    @Test
    public void matrixForReturnsAFreshCopy() {
        float[] first = ChannelMix.matrixFor(ChannelMix.IR_COLOR);
        first[0] = 42f;
        float[] second = ChannelMix.matrixFor(ChannelMix.IR_COLOR);
        assertEquals(0.15f, second[0], EPS);
    }

    private static float[] mix(float[] m, float r, float g, float b) {
        return new float[] {
                m[0] * r + m[1] * g + m[2] * b,
                m[3] * r + m[4] * g + m[5] * b,
                m[6] * r + m[7] * g + m[8] * b
        };
    }
}
