package amirz.dngprocessor.parser;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Tests for {@link LosslessJpeg}. The test encoder below writes a minimal
 * standards-conforming lossless JPEG (SOF3, one component) using a small
 * canonical Huffman table, so the decoder is checked against known pixel values
 * for every predictor, precision, restart mode and point transform.
 */
public class LosslessJpegTest {
    /**
     * Canonical Huffman table used by the test encoder. Code lengths are
     * deliberately mixed so the decoder exercises its per-length lookup, not a
     * single fixed code length.
     */
    private static final int[] HUFF_COUNTS = new int[17];
    private static final int[] HUFF_VALUES = {
            3, 0, 7, 1, 2, 4, 5, 6, 8, 9, 10, 11, 12, 13, 14, 15, 16
    };
    private static final int[] CODES = new int[17];

    static {
        HUFF_COUNTS[2] = 1;
        HUFF_COUNTS[3] = 1;
        HUFF_COUNTS[4] = 2;
        HUFF_COUNTS[5] = 12;
        // One 9-bit code (for the special -32768 symbol) exercises the
        // decoder's long-code path; the remaining codes hit the fast table.
        HUFF_COUNTS[9] = 1;

        int code = 0;
        int k = 0;
        for (int len = 1; len <= 16; len++) {
            for (int i = 0; i < HUFF_COUNTS[len]; i++) {
                CODES[HUFF_VALUES[k++]] = (len << 16) | code;
                code++;
            }
            code <<= 1;
        }
    }

    @Test
    public void decodesPixel4aRealTile() throws IOException {
        byte[] jpeg = readResource("/ljpeg/pixel4a-tile.bin");
        LosslessJpeg.Image image = LosslessJpeg.decode(jpeg, 0, jpeg.length);

        // 256x256 CFA tile, encoded as 128x256 with two interleaved components.
        assertEquals(128, image.width);
        assertEquals(256, image.height);
        assertEquals(2, image.components);
        assertEquals(16, image.precision);
        assertEquals(65536, image.samples.length);

        long sum = 0;
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        for (char sample : image.samples) {
            int value = sample;
            sum += value;
            if (value < min) {
                min = value;
            }
            if (value > max) {
                max = value;
            }
        }
        assertEquals(1052, min);
        assertEquals(16368, max);
        assertEquals(3019.387, (double) sum / image.samples.length, 0.01);
    }

    @Test
    public void mapsPixel4aTileIntoImageBuffer() throws IOException {
        byte[] jpeg = readResource("/ljpeg/pixel4a-tile.bin");
        LosslessJpeg.Image image = LosslessJpeg.decode(jpeg, 0, jpeg.length);

        int width = 256;
        int height = 256;
        byte[] out = new byte[width * height * 2];
        int copied = LosslessJpeg.copyBlockSamples(image.samples, out, width, 0, 0,
                256, 256, 256, 256, 1);
        assertEquals(65536, copied);

        long sum = 0;
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        for (int i = 0; i < out.length; i += 2) {
            int value = (out[i] & 0xFF) | ((out[i + 1] & 0xFF) << 8);
            sum += value;
            if (value < min) {
                min = value;
            }
            if (value > max) {
                max = value;
            }
        }
        assertEquals(1052, min);
        assertEquals(16368, max);
        assertEquals(3019.387, (double) sum / (width * height), 0.01);
    }

    @Test
    public void reconstructs12BitValuesAcrossTheFullRange() {
        int width = 7;
        int[][] pixels = {
                { 0, 4095, 0, 4095, 1, 4094, 0 },
                { 4095, 0, 4095, 0, 4094, 1, 4095 }
        };
        for (int predictor = 1; predictor <= 7; predictor++) {
            byte[] jpeg = encode(width, pixels.length, 12, predictor, 0, 0, pixels);
            LosslessJpeg.Image image = LosslessJpeg.decode(jpeg, 0, jpeg.length);
            assertPixels(pixels, 0, image);
        }
    }

    @Test
    public void decodes12BitDifferencesWrappedAtTwelveBits() {
        int width = 29;
        int height = 13;
        int[][] pixels = randomImage(width, height, 12, 9101);
        for (int predictor = 1; predictor <= 7; predictor++) {
            // Some non-conforming encoders wrap differences at 2^P instead of
            // 2^16. The decoded samples must still be in range and exact.
            byte[] jpeg = encode(width, height, 12, predictor, 0, 0, pixels, true);
            LosslessJpeg.Image image = LosslessJpeg.decode(jpeg, 0, jpeg.length);
            assertPixels(pixels, 0, image);
        }
    }

    @Test
    public void decodes8BitWithAllPredictors() {
        for (int predictor = 1; predictor <= 7; predictor++) {
            int width = 11;
            int height = 7;
            int[][] pixels = randomImage(width, height, 8, 1000 + predictor);
            byte[] jpeg = encode(width, height, 8, predictor, 0, 0, pixels);

            LosslessJpeg.Image image = LosslessJpeg.decode(jpeg, 0, jpeg.length);

            assertEquals(8, image.precision);
            assertPixels(pixels, 0, image);
        }
    }

    @Test
    public void decodes12BitWithAllPredictors() {
        for (int predictor = 1; predictor <= 7; predictor++) {
            int width = 13;
            int height = 5;
            int[][] pixels = randomImage(width, height, 12, 2000 + predictor);
            byte[] jpeg = encode(width, height, 12, predictor, 0, 0, pixels);

            LosslessJpeg.Image image = LosslessJpeg.decode(jpeg, 0, jpeg.length);

            assertEquals(12, image.precision);
            assertPixels(pixels, 0, image);
        }
    }

    @Test
    public void decodes16BitAndNegativeDifferenceCategory16() {
        int width = 9;
        int height = 6;
        int[][] pixels = randomImage(width, height, 16, 3001);
        // 0 - 2^15 is exactly -32768, coded with the special SSSS = 16 symbol.
        pixels[0][0] = 0;
        pixels[0][1] = 0xFFFF;
        pixels[height - 1][width - 1] = 0x8000;

        for (int predictor = 1; predictor <= 7; predictor++) {
            byte[] jpeg = encode(width, height, 16, predictor, 0, 0, pixels);
            LosslessJpeg.Image image = LosslessJpeg.decode(jpeg, 0, jpeg.length);
            assertEquals(16, image.precision);
            assertPixels(pixels, 0, image);
        }
    }

    @Test
    public void decodesStuffedBytes() {
        int width = 64;
        int height = 64;
        int[][] pixels = randomImage(width, height, 8, 4001);
        byte[] jpeg = encode(width, height, 8, 1, 0, 0, pixels);

        assertTrue("test stream should contain 0xFF00 stuffing", countStuffed(jpeg) > 0);

        LosslessJpeg.Image image = LosslessJpeg.decode(jpeg, 0, jpeg.length);
        assertPixels(pixels, 0, image);
    }

    @Test
    public void decodesRestartMarkersInsideRows() {
        int width = 7;
        int height = 5;
        int interval = 3; // 7 % 3 != 0, so markers land mid-row
        int[][] pixels = randomImage(width, height, 12, 5001);
        byte[] jpeg = encode(width, height, 12, 4, 0, interval, pixels);

        assertTrue(expectedRestarts(width * height, interval) > 0);
        assertEquals(expectedRestarts(width * height, interval), countRestarts(jpeg));

        LosslessJpeg.Image image = LosslessJpeg.decode(jpeg, 0, jpeg.length);
        assertPixels(pixels, 0, image);
    }

    @Test
    public void decodesRowAlignedRestartMarkers() {
        int width = 8;
        int height = 6;
        int interval = 16;
        int[][] pixels = randomImage(width, height, 8, 6001);
        byte[] jpeg = encode(width, height, 8, 6, 0, interval, pixels);

        assertEquals(expectedRestarts(width * height, interval), countRestarts(jpeg));

        LosslessJpeg.Image image = LosslessJpeg.decode(jpeg, 0, jpeg.length);
        assertPixels(pixels, 0, image);
    }

    @Test
    public void decodesInterleavedComponentsWithRestartMarkers() {
        int width = 7;
        int height = 5;
        int components = 2;
        // An MCU is one sample per component, i.e. one pixel position. With
        // interval 3 a marker appears every 3 pixels, not every 3 samples, so
        // markers land inside a row.
        int interval = 3;
        int[][] rows = randomRows(width, height, components, 12, 8001);
        byte[] jpeg = encode(width, height, components, 12, 4, 0, interval, rows, false);

        assertEquals(expectedRestarts(width * height, interval), countRestarts(jpeg));

        LosslessJpeg.Image image = LosslessJpeg.decode(jpeg, 0, jpeg.length);
        assertEquals(components, image.components);
        assertRows(rows, image, 0);
    }

    @Test
    public void decodesInterleavedComponentsWithRowAlignedRestarts() {
        int width = 6;
        int height = 4;
        int components = 2;
        int interval = width;
        int[][] rows = randomRows(width, height, components, 8, 8101);
        byte[] jpeg = encode(width, height, components, 8, 7, 0, interval, rows, false);

        assertEquals(expectedRestarts(width * height, interval), countRestarts(jpeg));

        LosslessJpeg.Image image = LosslessJpeg.decode(jpeg, 0, jpeg.length);
        assertEquals(components, image.components);
        assertRows(rows, image, 0);
    }

    @Test
    public void threeComponentBlocksAreWrittenInterleaved() {
        int width = 3;
        int height = 2;
        int components = 3;
        int[][] rows = randomRows(width, height, components, 16, 8201);
        byte[] jpeg = encode(width, height, components, 16, 4, 0, 0, rows, false);
        LosslessJpeg.Image image = LosslessJpeg.decode(jpeg, 0, jpeg.length);

        byte[] out = new byte[width * height * components * 2];
        int copied = LosslessJpeg.copyBlockSamples(image.samples, out, width,
                0, 0, width, height, width, height, components);
        assertEquals(width * height * components, copied);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                for (int c = 0; c < components; c++) {
                    int i = ((y * width + x) * components + c) * 2;
                    int value = (out[i] & 0xff) | ((out[i + 1] & 0xff) << 8);
                    assertEquals("sample " + x + "," + y + "/" + c,
                            rows[y][x * components + c], value);
                }
            }
        }
    }

    @Test
    public void threeComponentBlockCropsPaddingPerSample() {
        // A 4x1 block of RGB samples, of which only three pixels are visible.
        char[] samples = new char[4 * 3];
        for (int i = 0; i < samples.length; i++) {
            samples[i] = (char) (i + 1);
        }
        byte[] out = new byte[3 * 3 * 2];
        int copied = LosslessJpeg.copyBlockSamples(samples, out, 3,
                0, 0, 4, 1, 3, 1, 3);
        assertEquals(9, copied);
        for (int i = 0; i < 9; i++) {
            int value = (out[i * 2] & 0xff) | ((out[i * 2 + 1] & 0xff) << 8);
            assertEquals(i + 1, value);
        }
    }

    @Test
    public void appliesPointTransformWithoutOverflow() {
        int width = 9;
        int height = 4;
        int pt = 2;
        int[][] pixels = randomImage(width, height, 12, 7001);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                pixels[y][x] &= ~((1 << pt) - 1);
            }
        }

        byte[] jpeg = encode(width, height, 12, 3, pt, 0, pixels);
        LosslessJpeg.Image image = LosslessJpeg.decode(jpeg, 0, jpeg.length);

        // Encoded samples are shifted right by pt and restored on output.
        assertPixels(pixels, 0, image);
    }

    @Test
    public void rejectsTruncatedEntropyData() {
        int width = 12;
        int height = 9;
        int[][] pixels = randomImage(width, height, 8, 8001);
        byte[] jpeg = encode(width, height, 8, 1, 0, 0, pixels);

        int start = entropyStart(jpeg);
        int cut = start + (jpeg.length - start) / 2;
        expectParseException(jpeg, cut);
    }

    @Test
    public void rejectsMissingSoi() {
        byte[] jpeg = encode(4, 4, 8, 1, 0, 0, randomImage(4, 4, 8, 9001));
        jpeg[0] = 0x00;
        expectParseException(jpeg, jpeg.length);
    }

    @Test
    public void rejectsDctProcess() {
        byte[] jpeg = encode(4, 4, 8, 1, 0, 0, randomImage(4, 4, 8, 9002));
        int sof = findMarker(jpeg, 0xC3);
        assertTrue(sof >= 0);
        jpeg[sof + 1] = (byte) 0xC0; // baseline DCT, not lossless
        expectParseException(jpeg, jpeg.length);
    }

    @Test
    public void rejectsUnsupportedPrecision() {
        byte[] jpeg = encode(4, 4, 8, 1, 0, 0, randomImage(4, 4, 8, 9003));
        int sof = findMarker(jpeg, 0xC3);
        assertTrue(sof >= 0);
        jpeg[sof + 4] = 17; // precision byte: 2 length bytes, then P
        expectParseException(jpeg, jpeg.length);
    }

    private static void expectParseException(byte[] jpeg, int end) {
        try {
            LosslessJpeg.decode(jpeg, 0, end);
            fail("expected ParseException");
        } catch (ParseException expected) {
            // Expected: malformed input must never decode to silent garbage.
        }
    }

    private static void assertPixels(int[][] pixels, int pt, LosslessJpeg.Image image) {
        int height = pixels.length;
        int width = pixels[0].length;
        assertEquals(width, image.width);
        assertEquals(height, image.height);
        assertEquals(1, image.components);
        assertEquals(width * height, image.samples.length);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int expected = (pixels[y][x] >> pt) << pt;
                assertEquals("pixel " + x + "," + y, expected, image.samples[y * width + x]);
            }
        }
    }

    private static void assertRows(int[][] rows, LosslessJpeg.Image image, int pt) {
        int height = rows.length;
        int components = image.components;
        int width = rows[0].length / components;
        assertEquals(width, image.width);
        assertEquals(height, image.height);
        assertEquals((long) width * height * components, image.samples.length);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                for (int c = 0; c < components; c++) {
                    int expected = (rows[y][x * components + c] >> pt) << pt;
                    assertEquals("sample " + x + "," + y + "/" + c, expected,
                            image.samples[(y * width + x) * components + c]);
                }
            }
        }
    }

    private static int expectedRestarts(int samples, int interval) {
        return (samples - 1) / interval;
    }

    /**
     * Random image where every pixel carries {@code components} samples, laid
     * out row-major with the components inside the pixel.
     */
    private static int[][] randomRows(int width, int height, int components, int precision,
                                      long seed) {
        int mask = (1 << precision) - 1;
        int[][] rows = new int[height][width * components];
        long state = seed;
        for (int y = 0; y < height; y++) {
            for (int i = 0; i < width * components; i++) {
                state = state * 6364136223846793005L + 1442695040888963407L;
                rows[y][i] = (int) ((state >>> 33) & mask);
            }
        }
        return rows;
    }

    private static int[][] randomImage(int width, int height, int precision, long seed) {
        int mask = (1 << precision) - 1;
        int[][] pixels = new int[height][width];
        long state = seed;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                state = state * 6364136223846793005L + 1442695040888963407L;
                pixels[y][x] = (int) ((state >>> 33) & mask);
            }
        }
        return pixels;
    }

    private static byte[] readResource(String name) throws IOException {
        try (InputStream in = LosslessJpegTest.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IOException("Missing test resource " + name);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static void writeSymbol(BitWriter writer, int symbol) {
        int packed = CODES[symbol];
        writer.bits(packed & 0xFFFF, packed >>> 16);
    }

    private static void writeDifference(BitWriter writer, int difference) {
        if (difference == 0) {
            writeSymbol(writer, 0);
            return;
        }
        if (difference == -32768) {
            writeSymbol(writer, 16);
            return;
        }
        int magnitude = difference < 0 ? -difference : difference;
        int size = 32 - Integer.numberOfLeadingZeros(magnitude);
        writeSymbol(writer, size);
        int value = difference < 0 ? difference + (1 << size) - 1 : difference;
        writer.bits(value, size);
    }

    private static int predict(int predictor, int ra, int rb, int rc) {
        switch (predictor) {
            case 2:
                return rb;
            case 3:
                return rc;
            case 4:
                return ra + rb - rc;
            case 5:
                return ra + ((rb - rc) >> 1);
            case 6:
                return rb + ((ra - rc) >> 1);
            case 7:
                return (ra + rb) >> 1;
            default:
                return ra;
        }
    }

    /**
     * Encodes a single-component lossless JPEG. Pixels are right-shifted by
     * {@code pt} before prediction, as T.81 requires.
     */
    private static byte[] encode(int width, int height, int precision, int predictor, int pt,
                                 int restartInterval, int[][] pixels) {
        return encode(width, height, precision, predictor, pt, restartInterval, pixels, false);
    }

    private static byte[] encode(int width, int height, int precision, int predictor, int pt,
                                 int restartInterval, int[][] pixels, boolean wrapAtPrecision) {
        return encode(width, height, 1, precision, predictor, pt, restartInterval, pixels,
                wrapAtPrecision);
    }

    /**
     * Encodes a lossless JPEG with {@code components} 1x1 components in a single
     * interleaved scan. {@code rows[y][x * components + c]} is the sample of
     * component {@code c} at pixel {@code x}.
     */
    private static byte[] encode(int width, int height, int components, int precision,
                                 int predictor, int pt, int restartInterval, int[][] rows,
                                 boolean wrapAtPrecision) {
        BitWriter out = new BitWriter();
        out.raw(0xFF);
        out.raw(0xD8);

        // DHT with one DC table.
        out.raw(0xFF);
        out.raw(0xC4);
        out.raw16(2 + 1 + 16 + HUFF_VALUES.length);
        out.raw(0x00);
        for (int i = 1; i <= 16; i++) {
            out.raw(HUFF_COUNTS[i]);
        }
        for (int value : HUFF_VALUES) {
            out.raw(value);
        }

        // SOF3: lossless, Huffman, all components 1x1.
        out.raw(0xFF);
        out.raw(0xC3);
        out.raw16(8 + 3 * components);
        out.raw(precision);
        out.raw16(height);
        out.raw16(width);
        out.raw(components);
        for (int c = 1; c <= components; c++) {
            out.raw(c);
            out.raw(0x11);
            out.raw(0x00);
        }

        if (restartInterval > 0) {
            out.raw(0xFF);
            out.raw(0xDD);
            out.raw16(4);
            out.raw16(restartInterval);
        }

        // SOS: every component in one scan, DC table 0, predictor, Pt = Al.
        out.raw(0xFF);
        out.raw(0xDA);
        out.raw16(6 + 2 * components);
        out.raw(components);
        for (int c = 1; c <= components; c++) {
            out.raw(c);
            out.raw(0x00);
        }
        out.raw(predictor);
        out.raw(0);
        out.raw(pt);

        int rowLen = width * components;
        int[][] coded = new int[height][rowLen];
        for (int y = 0; y < height; y++) {
            for (int i = 0; i < rowLen; i++) {
                coded[y][i] = rows[y][i] >> pt;
            }
        }

        int initial = 1 << (precision - pt - 1);
        int remaining = restartInterval;
        int restartIndex = 0;
        boolean firstPixel = true;
        boolean firstRow = true;

        for (int y = 0; y < height; y++) {
            boolean restartedAtRowEnd = false;
            for (int x = 0; x < width; x++) {
                for (int c = 0; c < components; c++) {
                    int index = x * components + c;
                    int value = coded[y][index];
                    int prediction;
                    if (firstPixel) {
                        prediction = initial;
                    } else if (firstRow) {
                        prediction = x == 0 ? initial : coded[y][index - components];
                    } else if (x == 0) {
                        prediction = coded[y - 1][c];
                    } else {
                        prediction = predict(predictor, coded[y][index - components],
                                coded[y - 1][index], coded[y - 1][index - components]);
                    }

                    int difference;
                    if (wrapAtPrecision && precision < 16) {
                        difference = value - prediction;
                        int modulus = 1 << precision;
                        if (difference >= modulus / 2) {
                            difference -= modulus;
                        } else if (difference < -modulus / 2) {
                            difference += modulus;
                        }
                    } else {
                        difference = (value - prediction) & 0xFFFF;
                        if (difference > 0x7FFF) {
                            difference -= 0x10000;
                        }
                    }
                    writeDifference(out, difference);
                }
                firstPixel = false;

                // Restart intervals count MCUs; for an interleaved lossless
                // scan one MCU is a single pixel position, not one sample.

                if (restartInterval > 0 && (y != height - 1 || x != width - 1)) {
                    if (--remaining == 0) {
                        out.flushByte();
                        out.raw(0xFF);
                        out.raw(0xD0 + (restartIndex & 7));
                        restartIndex++;
                        remaining = restartInterval;
                        firstPixel = true;
                        firstRow = true;
                        restartedAtRowEnd = x == width - 1;
                    }
                }
            }
            firstRow = restartedAtRowEnd;
        }

        out.flushByte();
        out.raw(0xFF);
        out.raw(0xD9);
        return out.toByteArray();
    }

    private static int entropyStart(byte[] jpeg) {
        int p = 2;
        while (p + 3 < jpeg.length) {
            if ((jpeg[p] & 0xFF) != 0xFF) {
                return -1;
            }
            int marker = jpeg[p + 1] & 0xFF;
            int length = ((jpeg[p + 2] & 0xFF) << 8) | (jpeg[p + 3] & 0xFF);
            if (marker == 0xDA) {
                return p + 2 + length;
            }
            p += 2 + length;
        }
        return -1;
    }

    private static int findMarker(byte[] jpeg, int marker) {
        for (int i = 0; i + 1 < jpeg.length; i++) {
            if ((jpeg[i] & 0xFF) == 0xFF && (jpeg[i + 1] & 0xFF) == marker) {
                return i;
            }
        }
        return -1;
    }

    private static int countStuffed(byte[] jpeg) {
        int start = entropyStart(jpeg);
        int count = 0;
        for (int i = start; i + 1 < jpeg.length; i++) {
            if ((jpeg[i] & 0xFF) == 0xFF && (jpeg[i + 1] & 0xFF) == 0x00) {
                count++;
            }
        }
        return count;
    }

    private static int countRestarts(byte[] jpeg) {
        int start = entropyStart(jpeg);
        int count = 0;
        for (int i = start; i + 1 < jpeg.length; i++) {
            if ((jpeg[i] & 0xFF) == 0xFF) {
                int m = jpeg[i + 1] & 0xFF;
                if (m >= 0xD0 && m <= 0xD7) {
                    count++;
                }
            }
        }
        return count;
    }

    private static final class BitWriter {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private int buffer;
        private int count;

        void bit(int value) {
            buffer = (buffer << 1) | (value & 1);
            if (++count == 8) {
                flushByte();
            }
        }

        void bits(int value, int size) {
            for (int i = size - 1; i >= 0; i--) {
                bit((value >>> i) & 1);
            }
        }

        void flushByte() {
            if (count == 0) {
                return;
            }
            int padding = 8 - count;
            int value = (buffer << padding) | ((1 << padding) - 1);
            out.write(value & 0xFF);
            if ((value & 0xFF) == 0xFF) {
                out.write(0x00);
            }
            buffer = 0;
            count = 0;
        }

        void raw(int value) {
            out.write(value & 0xFF);
        }

        void raw16(int value) {
            raw(value >> 8);
            raw(value);
        }

        byte[] toByteArray() {
            return out.toByteArray();
        }
    }
}
