package amirz.dngprocessor.legacy;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public class GreenBalanceTest {
    private static final byte[] GBRG = {1, 2, 0, 1};
    private static final byte[] RGGB = {0, 1, 1, 2};

    @Test
    public void detectsGbrgImbalanceAndReturnsRatioMap() {
        byte[] raw = raw(GBRG, 64, 48, 1000, 1075);
        GreenBalance.Map map = GreenBalance.analyze(raw, 64, 48, GBRG,
                new int[]{0, 0, 0, 0}, 4095);
        assertNotNull(map);
        assertEquals(0.93f, map.medianRatio, 0.01f);
        for (float ratio : map.ratios) {
            assertEquals(0.93f, ratio, 0.01f);
        }
    }

    @Test
    public void detectsRggbImbalance() {
        byte[] raw = raw(RGGB, 64, 48, 930, 1000);
        GreenBalance.Map map = GreenBalance.analyze(raw, 64, 48, RGGB,
                new int[]{0, 0, 0, 0}, 4095);
        assertNotNull(map);
        assertEquals(0.93f, map.medianRatio, 0.01f);
    }

    @Test
    public void leavesBalancedSensorUntouched() {
        byte[] raw = raw(GBRG, 64, 48, 1000, 1000);
        assertNull(GreenBalance.analyze(raw, 64, 48, GBRG,
                new int[]{0, 0, 0, 0}, 4095));
    }

    @Test
    public void rejectsNonBayerPattern() {
        byte[] raw = raw(GBRG, 64, 48, 1000, 1075);
        assertNull(GreenBalance.analyze(raw, 64, 48, new byte[]{0, 0, 0, 0},
                new int[]{0, 0, 0, 0}, 4095));
    }

    private static byte[] raw(byte[] cfa, int width, int height,
                              int firstGreen, int secondGreen) {
        byte[] raw = new byte[width * height * 2];
        boolean greenEvenEven = cfa[0] == 1 && cfa[3] == 1;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                boolean green = greenEvenEven
                        ? (x & 1) == (y & 1)
                        : (x & 1) != (y & 1);
                boolean first = greenEvenEven
                        ? (x & 1) == 0 && (y & 1) == 0
                        : (x & 1) == 1 && (y & 1) == 0;
                int value = green ? (first ? firstGreen : secondGreen) : 500;
                int off = (y * width + x) * 2;
                raw[off] = (byte) value;
                raw[off + 1] = (byte) (value >>> 8);
            }
        }
        return raw;
    }
}
