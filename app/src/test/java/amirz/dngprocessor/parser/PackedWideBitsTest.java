package amirz.dngprocessor.parser;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/**
 * Packed 10- and 14-bit uncompressed strips. The packer below is written from
 * the TIFF 6.0 description (MSB-first bit stream, every row starting on a byte
 * boundary) and is independent from the reader, so a round trip checks the bit
 * order rather than repeating it.
 */
public class PackedWideBitsTest {
    private static final int[] BITS = { 10, 14 };

    /** Packs rows of {@code bits}-wide samples, MSB first, rows byte aligned. */
    private static byte[] pack(int bits, int[][] rows) {
        int rowBytes = 0;
        for (int[] row : rows) {
            rowBytes = Math.max(rowBytes, (row.length * bits + 7) / 8);
        }
        byte[] out = new byte[rowBytes * rows.length];
        for (int r = 0; r < rows.length; r++) {
            int bit = 0;
            for (int value : rows[r]) {
                for (int b = 0; b < bits; b++) {
                    if (((value >>> (bits - 1 - b)) & 1) != 0) {
                        int at = r * rowBytes + (bit >>> 3);
                        out[at] |= (byte) (0x80 >>> (bit & 7));
                    }
                    bit++;
                }
            }
        }
        return out;
    }

    /** Fills the padding bits after the last sample of every row with ones. */
    private static void fillRowPadding(int bits, int width, byte[] packed) {
        int rowBytes = (width * bits + 7) / 8;
        int padding = rowBytes * 8 - width * bits;
        if (padding == 0) {
            return;
        }
        int lastByteMask = (1 << padding) - 1;
        for (int r = 0; r < packed.length / rowBytes; r++) {
            packed[r * rowBytes + rowBytes - 1] |= (byte) lastByteMask;
        }
    }

    private static int[] samples(byte[] out) {
        int[] values = new int[out.length / 2];
        for (int i = 0; i < values.length; i++) {
            values[i] = (out[i * 2] & 0xFF) | ((out[i * 2 + 1] & 0xFF) << 8);
        }
        return values;
    }

    private static int max(int bits) {
        return (1 << bits) - 1;
    }

    @Test
    public void roundTripsEvenWidth() {
        for (int bits : BITS) {
            int max = max(bits);
            int[][] rows = {
                    { 0, 1, max / 2, max - 1, max, 3 },
                    { max, 0, 100, 200, 300, max - 2 },
                    { max / 4, max - 3, 777, 1, max / 2 + 1, 0 },
            };
            byte[] packed = pack(bits, rows);
            byte[] out = UncompressedReader.read(packed, 0, packed.length,
                    new int[] { 0 }, new int[] { packed.length },
                    6, 3, 3, bits, null);

            int[] flat = new int[18];
            int n = 0;
            for (int[] row : rows) {
                for (int v : row) {
                    flat[n++] = v;
                }
            }
            assertArrayEqualsInts(bits, flat, samples(out));
        }
    }

    @Test
    public void roundTripsOddWidthWithRowPadding() {
        for (int bits : BITS) {
            int max = max(bits);
            int[][] rows = {
                    { 100, 200, 300, max, 0 },
                    { max, 400, 300, 200, 100 },
            };
            byte[] packed = pack(bits, rows);
            int rowBytes = (5 * bits + 7) / 8;
            assertEquals(2 * rowBytes, packed.length);
            // Padding bits are not part of any sample and must be ignored.
            fillRowPadding(bits, 5, packed);

            byte[] out = UncompressedReader.read(packed, 0, packed.length,
                    new int[] { 0 }, new int[] { packed.length },
                    5, 2, 2, bits, null);
            assertArrayEqualsInts(bits, new int[] { 100, 200, 300, max, 0, max, 400, 300, 200, 100 },
                    samples(out));
        }
    }

    @Test
    public void roundTripsSingleSampleRows() {
        for (int bits : BITS) {
            int max = max(bits);
            int[][] rows = { { 0 }, { max }, { 1 }, { max - 1 } };
            byte[] packed = pack(bits, rows);
            int rowBytes = (bits + 7) / 8;
            assertEquals(4 * rowBytes, packed.length);

            byte[] out = UncompressedReader.read(packed, 0, packed.length,
                    new int[] { 0 }, new int[] { packed.length },
                    1, 4, 4, bits, null);
            assertArrayEqualsInts(bits, new int[] { 0, max, 1, max - 1 }, samples(out));
        }
    }

    @Test
    public void readsMultipleStrips() {
        for (int bits : BITS) {
            int width = 4;
            int height = 5;
            int rowsPerStrip = 2;
            int[][] rows = new int[height][width];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    rows[y][x] = y * 100 + x;
                }
            }
            byte[] packed = pack(bits, rows);
            int rowBytes = (width * bits + 7) / 8;
            int stripBytes = rowsPerStrip * rowBytes;
            int[] offsets = new int[3];
            int[] counts = new int[3];
            for (int s = 0; s < 3; s++) {
                offsets[s] = s * stripBytes;
                counts[s] = s == 2 ? rowBytes : stripBytes;
            }
            byte[] out = UncompressedReader.read(packed, 0, packed.length,
                    offsets, counts, width, height, rowsPerStrip, bits, null);

            int[] expected = new int[width * height];
            int n = 0;
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    expected[n++] = rows[y][x];
                }
            }
            assertArrayEqualsInts(bits, expected, samples(out));
        }
    }

    @Test
    public void appliesLinearizationTable() {
        for (int bits : BITS) {
            int max = max(bits);
            int[] table = new int[max + 1];
            for (int i = 0; i < table.length; i++) {
                table[i] = Math.min(65535, i * 3 + 1);
            }
            byte[] packed = pack(bits, new int[][] { { 0, 1, max } });
            byte[] out = UncompressedReader.read(packed, 0, packed.length,
                    new int[] { 0 }, new int[] { packed.length },
                    3, 1, 1, bits, table);
            assertArrayEqualsInts(bits,
                    new int[] { 1, 4, Math.min(65535, max * 3 + 1) }, samples(out));
        }
    }

    @Test
    public void rejectsTruncatedStrip() {
        for (int bits : BITS) {
            byte[] packed = pack(bits, new int[][] {
                    { 1, 2, 3, 4 },
                    { 5, 6, 7, 8 },
            });
            int cut = packed.length - 1;
            try {
                UncompressedReader.read(packed, 0, packed.length,
                        new int[] { 0 }, new int[] { cut },
                        4, 2, 2, bits, null);
                fail("expected ParseException for " + bits + "-bit strip");
            } catch (ParseException expected) {
                // the strip advertises fewer bytes than two rows need
            }
        }
    }

    @Test
    public void rejectsStripOutsideImageData() {
        for (int bits : BITS) {
            byte[] packed = pack(bits, new int[][] { { 1, 2, 3, 4 } });
            try {
                UncompressedReader.read(packed, 0, packed.length - 1,
                        new int[] { 0 }, new int[] { packed.length },
                        4, 1, 1, bits, null);
                fail("expected ParseException for " + bits + "-bit strip");
            } catch (ParseException expected) {
                // the strip runs past the end of the image data
            }
        }
    }

    @Test
    public void rejectsMissingRows() {
        for (int bits : BITS) {
            byte[] packed = pack(bits, new int[][] { { 1, 2, 3, 4 } });
            try {
                UncompressedReader.read(packed, 0, packed.length,
                        new int[] { 0 }, new int[] { packed.length },
                        4, 2, 1, bits, null);
                fail("expected ParseException for " + bits + "-bit image");
            } catch (ParseException expected) {
                // only one of the two rows is covered by a strip
            }
        }
    }

    private static void assertArrayEqualsInts(int bits, int[] expected, int[] actual) {
        assertEquals(bits + "-bit samples", Arrays.toString(expected), Arrays.toString(actual));
    }
}
