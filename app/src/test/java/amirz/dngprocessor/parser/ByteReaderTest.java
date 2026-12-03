package amirz.dngprocessor.parser;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

public class ByteReaderTest {
    @Test
    public void wrapUsesLittleEndianWithoutCopying() {
        byte[] bytes = { 1, 2, 3, 4 };
        ByteBuffer buffer = ByteReader.wrap(bytes);

        assertEquals(ByteOrder.LITTLE_ENDIAN, buffer.order());
        assertSame(bytes, buffer.array());
        assertEquals(0x04030201, buffer.getInt());
    }

    @Test
    public void wrapBigEndianReadsNetworkOrder() {
        byte[] bytes = { 1, 2, 3, 4 };
        ByteBuffer buffer = ByteReader.wrapBigEndian(bytes);

        assertEquals(ByteOrder.BIG_ENDIAN, buffer.order());
        assertEquals(0x01020304, buffer.getInt());
        assertArrayEquals(bytes, buffer.array());
    }
}
