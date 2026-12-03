package amirz.dngprocessor.math;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class HistogramTest {
    private static float[] uniform(int pixels, float r, float g, float b, float luma) {
        float[] values = new float[pixels * 4];
        for (int i = 0; i < values.length; i += 4) {
            values[i] = r;
            values[i + 1] = g;
            values[i + 2] = b;
            values[i + 3] = luma;
        }
        return values;
    }

    @Test
    public void computesChannelMeansAndGeometricMeanLuminance() {
        Histogram histogram = new Histogram(uniform(16, 0.25f, 0.5f, 0.75f, 0.5f), 16);

        assertEquals(0.25f, histogram.sigma[0], 1e-6f);
        assertEquals(0.5f, histogram.sigma[1], 1e-6f);
        assertEquals(0.75f, histogram.sigma[2], 1e-6f);
        assertEquals(0.51f, histogram.logAvgLuminance, 1e-6f);
        assertEquals(257, histogram.hist.length);
        assertEquals(0f, histogram.hist[0], 0f);
        assertEquals(1f, histogram.hist[256], 1e-6f);
        assertTrue(histogram.gamma > 0f);
        assertTrue(Float.isFinite(histogram.gamma));
    }

    @Test
    public void flatImageBinsEveryPixelAndKeepsHistogramFinite() {
        // A constant luminance has no positive log-log slope, so the gamma fit has no samples.
        // It must fall back to 1 instead of dividing by zero.
        Histogram histogram = new Histogram(uniform(16, 0.5f, 0.5f, 0.5f, 0.5f), 16);

        assertEquals(1f, histogram.gamma, 0f);
        assertTrue(histogram.hist[128] > 0f);
        assertEquals(1f, histogram.hist[256], 1e-6f);
        for (float value : histogram.hist) {
            assertTrue(Float.isFinite(value));
        }
    }

    @Test
    public void blackImageDoesNotProduceNaN() {
        Histogram histogram = new Histogram(uniform(16, 0f, 0f, 0f, 0f), 16);

        assertEquals(1f, histogram.gamma, 0f);
        assertEquals(0f, histogram.hist[0], 0f);
        assertEquals(1f, histogram.hist[256], 1e-6f);
        for (float value : histogram.hist) {
            assertTrue(Float.isFinite(value));
        }
    }

    @Test
    public void clampsOutOfRangeLuminanceToTheEdgeBins() {
        float[] values = {
                -1f, 0f, 0f, -0.5f,
                0f, 0f, 0f, 1.5f,
        };
        Histogram histogram = new Histogram(values, 2);

        assertEquals(1f, histogram.hist[256], 1e-6f);
        assertTrue(histogram.hist[256] >= histogram.hist[0]);
        for (float value : histogram.hist) {
            assertTrue(Float.isFinite(value));
        }
    }

    @Test
    public void sigmaUsesTheSuppliedPixelCount() {
        // The class divides channel sums by whPixels, not by f.length / 4. Documents the contract
        // relied on by Analysis, which passes the downsampled texture dimensions.
        Histogram histogram = new Histogram(uniform(2, 1f, 1f, 1f, 0.5f), 4);
        assertEquals(0.5f, histogram.sigma[0], 1e-6f);
        assertEquals(0.5f, histogram.sigma[1], 1e-6f);
        assertEquals(0.5f, histogram.sigma[2], 1e-6f);
    }
}
