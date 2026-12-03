package amirz.dngprocessor.parser;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/**
 * Packed 12-bit uncompressed strips. The packer below is written from the
 * TIFF 6.0 description and is independent from the reader, so a round trip
 * checks the bit order rather than repeating it.
 */
public class Packed12Test {
    /** Packs rows of 12-bit samples, MSB first, each row starting on a byte. */
    private static byte[] pack(int[][] rows) {
        int rowBytes = 0;
        for (int[] row : rows) {
            rowBytes = Math.max(rowBytes, (row.length * 12 + 7) / 8);
        }
        byte[] out = new byte[rowBytes * rows.length];
        for (int r = 0; r < rows.length; r++) {
            int bit = 0;
            for (int value : rows[r]) {
                for (int b = 0; b < 12; b++) {
                    if (((value >>> (11 - b)) & 1) != 0) {
                        int at = r * rowBytes + (bit >>> 3);
                        out[at] |= (byte) (0x80 >>> (bit & 7));
                    }
                    bit++;
                }
            }
        }
        return out;
    }

    private static int[] samples(byte[] out) {
        int[] values = new int[out.length / 2];
        for (int i = 0; i < values.length; i++) {
            values[i] = (out[i * 2] & 0xFF) | ((out[i * 2 + 1] & 0xFF) << 8);
        }
        return values;
    }

    @Test
    public void roundTripsEvenWidth() {
        int[][] rows = {
                { 0, 1, 2048, 4095, 1234, 567 },
                { 4095, 0, 100, 200, 300, 400 },
                { 31, 4094, 777, 888, 999, 1000 },
        };
        byte[] packed = pack(rows);
        byte[] out = UncompressedReader.read(packed, 0, packed.length,
                new int[] { 0 }, new int[] { packed.length },
                6, 3, 3, 12, null);

        int[] flat = new int[18];
        int n = 0;
        for (int[] row : rows) {
            for (int v : row) {
                flat[n++] = v;
            }
        }
        assertArrayEqualsInts(flat, samples(out));
    }

    @Test
    public void roundTripsOddWidthWithRowPadding() {
        int[][] rows = {
                { 100, 200, 300, 400, 4095 },
                { 4095, 400, 300, 200, 100 },
        };
        byte[] packed = pack(rows);
        assertEquals(16, packed.length); // 8 bytes per row of five samples
        byte[] out = UncompressedReader.read(packed, 0, packed.length,
                new int[] { 0 }, new int[] { packed.length },
                5, 2, 2, 12, null);
        assertArrayEqualsInts(new int[] { 100, 200, 300, 400, 4095, 4095, 400, 300, 200, 100 },
                samples(out));
    }

    @Test
    public void readsMultipleStrips() {
        int width = 4;
        int height = 5;
        int rowsPerStrip = 2;
        int[][] rows = new int[height][width];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                rows[y][x] = y * 100 + x;
            }
        }
        byte[] packed = pack(rows);
        int rowBytes = (width * 12 + 7) / 8;
        int stripBytes = rowsPerStrip * rowBytes;
        int[] offsets = new int[3];
        int[] counts = new int[3];
        for (int s = 0; s < 3; s++) {
            offsets[s] = s * stripBytes;
            counts[s] = s == 2 ? 1 * rowBytes : stripBytes;
        }
        byte[] out = UncompressedReader.read(packed, 0, packed.length,
                offsets, counts, width, height, rowsPerStrip, 12, null);

        int[] expected = new int[width * height];
        int n = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                expected[n++] = rows[y][x];
            }
        }
        assertArrayEqualsInts(expected, samples(out));
    }

    @Test
    public void appliesLinearizationTable() {
        int[] table = new int[4096];
        for (int i = 0; i < table.length; i++) {
            table[i] = Math.min(65535, i * 2);
        }
        byte[] packed = pack(new int[][] { { 5, 4095 } });
        byte[] out = UncompressedReader.read(packed, 0, packed.length,
                new int[] { 0 }, new int[] { packed.length },
                2, 1, 1, 12, table);
        assertArrayEqualsInts(new int[] { 10, 8190 }, samples(out));
    }

    @Test
    public void rejectsShortStrip() {
        byte[] packed = pack(new int[][] { { 1, 2, 3, 4 }, { 5, 6, 7, 8 } });
        int cut = packed.length / 2;
        try {
            UncompressedReader.read(packed, 0, cut,
                    new int[] { 0 }, new int[] { cut },
                    4, 2, 2, 12, null);
            fail("expected ParseException");
        } catch (ParseException expected) {
            // the strip advertises fewer bytes than two rows need
        }
    }

    @Test
    public void rejectsUnsupportedBitDepth() {
        try {
            UncompressedReader.read(new byte[16], 0, 16,
                    new int[] { 0 }, new int[] { 16 }, 4, 1, 1, 9, null);
            fail("expected ParseException");
        } catch (ParseException expected) {
            // only 8, 10, 12, 14 and 16-bit uncompressed data is supported
        }
    }

    private static void assertArrayEqualsInts(int[] expected, int[] actual) {
        assertEquals(Arrays.toString(expected), Arrays.toString(actual));
    }
}
