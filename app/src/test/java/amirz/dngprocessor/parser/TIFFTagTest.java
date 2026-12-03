package amirz.dngprocessor.parser;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

public class TIFFTagTest {
    @Test
    public void readsByteArraysAsUnsignedInts() {
        // TagParser stores TIFF TYPE_Byte values as boxed Byte objects.
        TIFFTag tag = new TIFFTag(TIFF.TYPE_Byte,
                new Object[] { (byte) 0, (byte) 127, (byte) 128, (byte) 255 });

        assertArrayEquals(new byte[] { 0, 127, (byte) 128, (byte) 255 }, tag.getByteArray());
        assertArrayEquals(new int[] { 0, 127, 128, 255 }, tag.getIntArray());
    }

    @Test
    public void readsUIntArrays() {
        TIFFTag shortTag = new TIFFTag(TIFF.TYPE_UInt_16, new Object[] { 0, 65535 });
        assertArrayEquals(new int[] { 0, 65535 }, shortTag.getIntArray());
        assertEquals(0, shortTag.getInt());

        TIFFTag longTag = new TIFFTag(TIFF.TYPE_UInt_32, new Object[] { 123456, -1 });
        assertArrayEquals(new int[] { 123456, -1 }, longTag.getIntArray());
        assertEquals(123456, longTag.getInt());
    }

    @Test
    public void readsDoubleArraysAsFloats() {
        TIFFTag tag = new TIFFTag(TIFF.TYPE_Double, new Object[] { 1.5d, -2.25d });
        assertArrayEquals(new float[] { 1.5f, -2.25f }, tag.getFloatArray(), 0f);
    }

    @Test
    public void nonRationalTypesProduceNullRationalEntries() {
        TIFFTag tag = new TIFFTag(TIFF.TYPE_UInt_16, new Object[] { 1, 2 });
        assertEquals(2, tag.getRationalArray().length);
        assertNull(tag.getRationalArray()[0]);
        assertNull(tag.getRationalArray()[1]);
    }

    @Test
    public void rendersStringsAndCapsNumericListsAtTwenty() {
        TIFFTag string = new TIFFTag(TIFF.TYPE_String, new Object[] { 'h', 'i' });
        assertEquals("hi", string.toString());

        Object[] values = new Object[25];
        for (int i = 0; i < values.length; i++) {
            values[i] = i;
        }
        assertEquals("0 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 ",
                new TIFFTag(TIFF.TYPE_UInt_16, values).toString());
    }

    @Test
    public void missingTagThrowsOnAccess() {
        TIFFTag missing = TIFFTag.exceptionWrapper(0xC61A);
        try {
            missing.getInt();
            fail("expected TIFFTagException");
        } catch (TIFFTag.TIFFTagException expected) {
            assertEquals("TIFF tag 50714 not found", expected.getMessage());
        }
    }
}
