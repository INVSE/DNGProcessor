package amirz.dngprocessor.parser;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class UncompressedReaderTest {
    @Test
    public void eightBitSamplesUseLinearizationTable() {
        byte[] src = {1, 2, 3, 4};
        int[] table = new int[256];
        for (int i = 0; i < table.length; i++) {
            table[i] = i * 64;
        }
        byte[] out = UncompressedReader.read(src, 0, src.length, new int[]{0}, new int[]{4},
                2, 2, 2, 8, table);
        assertArrayEquals(new byte[]{64, 0, (byte) 128, 0, (byte) 192, 0, 0, 1}, out);
    }

    @Test
    public void sixteenBitSamplesAreCopiedVerbatim() {
        byte[] src = {1, 2, 3, 4, 5, 6, 7, 8};
        byte[] out = UncompressedReader.read(src, 0, src.length, new int[]{0}, new int[]{8},
                2, 2, 2, 16, null);
        assertArrayEquals(src, out);
    }

    @Test
    public void stripsWithOneRowAreConcatenated() {
        byte[] src = {1, 2, 3, 4};
        byte[] out = UncompressedReader.read(src, 0, src.length,
                new int[]{0, 2}, new int[]{2, 2}, 2, 2, 1, 8, null);
        assertArrayEquals(new byte[]{1, 0, 2, 0, 3, 0, 4, 0}, out);
    }

    @Test
    public void shortStripIsRejected() {
        try {
            UncompressedReader.read(new byte[2], 0, 2, new int[]{0}, new int[]{2},
                    4, 4, 4, 16, null);
            fail("Expected ParseException");
        } catch (ParseException expected) {
            // expected
        }
    }

    @Test
    public void packedTwelveBitIsUnpacked() {
        // Two 12-bit samples (0x0abc, 0x0def) in three bytes, MSB first.
        byte[] packed = { (byte) 0xab, (byte) 0xcd, (byte) 0xef };
        byte[] out = UncompressedReader.read(packed, 0, packed.length,
                new int[]{0}, new int[]{packed.length}, 2, 1, 1, 12, null);
        assertEquals(0xabc, (out[0] & 0xff) | ((out[1] & 0xff) << 8));
        assertEquals(0xdef, (out[2] & 0xff) | ((out[3] & 0xff) << 8));
    }
}
