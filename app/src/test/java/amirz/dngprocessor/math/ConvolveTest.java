package amirz.dngprocessor.math;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

public class ConvolveTest {
    private static final float DELTA = 1e-6f;

    private static void assertFloats(float[] expected, float[] actual) {
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) {
            assertEquals("index " + i, expected[i], actual[i], DELTA);
        }
    }

    @Test
    public void identityKernelReturnsInput() {
        float[] in = { 1f, -2f, 3.5f };
        assertFloats(in, Convolve.conv(in, new float[] { 1f }, true));
        assertFloats(in, Convolve.conv(in, new float[] { 1f }, false));
    }

    @Test
    public void movingSumReplicatesBothEdgesWhenNotCut() {
        float[] in = { 1f, 2f, 3f };
        // The kernel length is 2, so the full result has in.length + 1 entries with the
        // first/last sample replicated outside the input.
        assertFloats(new float[] { 2f, 3f, 5f, 6f }, Convolve.conv(in, new float[] { 1f, 1f }, false));
    }

    @Test
    public void cutDropsTheLeftPaddingAndKeepsInputLength() {
        float[] in = { 1f, 2f, 3f };
        float[] out = Convolve.conv(in, new float[] { 1f, 1f }, true);
        assertEquals(in.length, out.length);
        assertFloats(new float[] { 3f, 5f, 6f }, out);
    }

    @Test
    public void symmetricKernelPreservesAConstantSignal() {
        float[] in = new float[32];
        java.util.Arrays.fill(in, 7f);
        float[] kernel = { 0.25f, 0.5f, 0.25f };

        float[] cut = Convolve.conv(in, kernel, true);
        float[] full = Convolve.conv(in, kernel, false);
        assertEquals(in.length, cut.length);
        assertEquals(in.length + kernel.length - 1, full.length);
        for (float value : cut) {
            assertEquals(7f, value, DELTA);
        }
        for (float value : full) {
            assertEquals(7f, value, DELTA);
        }
    }

    @Test
    public void emptyInputProducesEmptyOutput() {
        assertArrayEquals(new float[0], Convolve.conv(new float[0], new float[] { 1f, 1f }, true), DELTA);
        assertArrayEquals(new float[0], Convolve.conv(new float[0], new float[] { 1f, 1f }, false), DELTA);
    }
}
