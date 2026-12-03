package amirz.dngprocessor.parser;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Tests for {@link LinearRawReader}: interleaved RGB samples assembled from
 * strips and tiles into the little-endian 16-bit buffer the pipeline uploads.
 */
public class LinearRawReaderTest {
    private static final int RGB = 3;

    @Test
    public void sixteenBitRgbStripIsCopiedVerbatim() {
        byte[] src = raw16(1, 2, 3, 4, 5, 6);
        byte[] out = LinearRawReader.read(src, 0, src.length,
                new int[]{0}, new int[]{src.length},
                2, 1, 2, 1, RGB, 16, null);
        assertArrayEquals(src, out);
    }

    @Test
    public void eightBitRgbUsesLinearizationTable() {
        byte[] src = {10, 20, 30, 40, 50, 60};
        int[] table = new int[256];
        for (int i = 0; i < table.length; i++) {
            table[i] = i * 2;
        }
        byte[] out = LinearRawReader.read(src, 0, src.length,
                new int[]{0}, new int[]{src.length},
                1, 2, 1, 2, RGB, 8, table);
        assertArrayEquals(raw16(20, 40, 60, 80, 100, 120), out);
    }

    @Test
    public void multipleStripsKeepRowOrder() {
        // Four rows of one RGB pixel, eight bits, two rows per strip.
        byte[] src = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12};
        byte[] out = LinearRawReader.read(src, 0, src.length,
                new int[]{0, 6}, new int[]{6, 6},
                1, 4, 1, 2, RGB, 8, null);
        assertArrayEquals(raw16(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), out);
    }

    @Test
    public void tileGridCropsPadding() {
        // Three pixels wide with 2x2 tiles: the last column is a pad sample.
        int tileWidth = 2;
        int tileBytes = tileWidth * RGB * 2 * 2;
        byte[] src = new byte[tileBytes * 2];
        // Left tile: (1,2,3) (4,5,6) / (7,8,9) (10,11,12)
        put16(src, 0, 1);
        put16(src, 1, 2);
        put16(src, 2, 3);
        put16(src, 3, 4);
        put16(src, 4, 5);
        put16(src, 5, 6);
        put16(src, 6, 7);
        put16(src, 7, 8);
        put16(src, 8, 9);
        put16(src, 9, 10);
        put16(src, 10, 11);
        put16(src, 11, 12);
        // Right tile: (13,14,15) pad / (16,17,18) pad
        int right = tileBytes / 2;
        put16(src, right, 13);
        put16(src, right + 1, 14);
        put16(src, right + 2, 15);
        put16(src, right + 3, 999);
        put16(src, right + 6, 16);
        put16(src, right + 7, 17);
        put16(src, right + 8, 18);
        put16(src, right + 9, 999);

        byte[] out = LinearRawReader.read(src, 0, src.length,
                new int[]{0, tileBytes}, new int[]{tileBytes, tileBytes},
                3, 2, tileWidth, 2, RGB, 16, null);
        assertArrayEquals(raw16(
                1, 2, 3, 4, 5, 6, 13, 14, 15,
                7, 8, 9, 10, 11, 12, 16, 17, 18), out);
    }

    @Test
    public void baseOffsetIsApplied() {
        byte[] payload = raw16(1, 2, 3);
        byte[] src = new byte[payload.length + 4];
        System.arraycopy(payload, 0, src, 4, payload.length);
        byte[] out = LinearRawReader.read(src, 4, src.length,
                new int[]{0}, new int[]{payload.length},
                1, 1, 1, 1, RGB, 16, null);
        assertArrayEquals(payload, out);
    }

    @Test
    public void shortBlockIsRejected() {
        try {
            LinearRawReader.read(new byte[6], 0, 6, new int[]{0}, new int[]{4},
                    1, 1, 1, 1, RGB, 16, null);
            fail("Expected ParseException");
        } catch (ParseException expected) {
            // One RGB pixel needs six bytes, not four.
        }
    }

    @Test
    public void packedTwelveBitIsRejected() {
        try {
            LinearRawReader.read(new byte[9], 0, 9, new int[]{0}, new int[]{9},
                    2, 1, 2, 1, RGB, 12, null);
            fail("Expected ParseException");
        } catch (ParseException expected) {
            // 12-bit LinearRaw packing is not defined well enough to guess.
        }
    }

    @Test
    public void wrongSamplesPerPixelIsRejected() {
        for (int spp : new int[]{1, 2, 4, 5}) {
            try {
                LinearRawReader.read(new byte[32], 0, 32, new int[]{0}, new int[]{32},
                        1, 1, 1, 1, spp, 16, null);
                fail("Expected ParseException for SamplesPerPixel=" + spp);
            } catch (ParseException expected) {
                // Only three-sample RGB is supported.
            }
        }
    }

    @Test
    public void cmykIsNamedInTheError() {
        try {
            LinearRawReader.checkSamplesPerPixel(4);
            fail("Expected ParseException");
        } catch (ParseException expected) {
            assertTrue(expected.getMessage().contains("CMYK"));
        }
    }

    @Test
    public void blockGridMustMatchOffsetCount() {
        try {
            LinearRawReader.read(new byte[32], 0, 32, new int[]{0}, new int[]{32},
                    4, 2, 2, 2, RGB, 16, null);
            fail("Expected ParseException");
        } catch (ParseException expected) {
            // A 4x2 image in 2x2 tiles needs two blocks, not a single offset.
        }
    }

    private static byte[] raw16(int... values) {
        byte[] bytes = new byte[values.length * 2];
        for (int i = 0; i < values.length; i++) {
            put16(bytes, i, values[i]);
        }
        return bytes;
    }

    /** Stores one 16-bit sample at a sample index inside a block-sized buffer. */
    private static void put16(byte[] bytes, int sampleIndex, int value) {
        bytes[sampleIndex * 2] = (byte) value;
        bytes[sampleIndex * 2 + 1] = (byte) (value >>> 8);
    }
}
