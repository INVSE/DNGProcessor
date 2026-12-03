package amirz.dngprocessor.parser;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class CFAPatternTest {
    @Test
    public void mapsAllFourBayerLayouts() {
        assertEquals(0, CFAPattern.get(new byte[] { 0, 1, 1, 2 })); // RGGB
        assertEquals(1, CFAPattern.get(new byte[] { 1, 0, 2, 1 })); // GRBG
        assertEquals(2, CFAPattern.get(new byte[] { 1, 2, 0, 1 })); // GBRG
        assertEquals(3, CFAPattern.get(new byte[] { 2, 1, 1, 0 })); // BGGR
    }

    @Test
    public void rejectsUnknownPattern() {
        assertEquals(-1, CFAPattern.get(new byte[] { 0, 0, 0, 0 }));
        assertEquals(-1, CFAPattern.get(new byte[] { 1, 1, 1, 1 }));
    }

    @Test
    public void rejectsWrongLengthAndNull() {
        assertEquals(-1, CFAPattern.get(new byte[] { 0, 1, 1 }));
        assertEquals(-1, CFAPattern.get(new byte[] { 0, 1, 1, 2, 0 }));
        assertEquals(-1, CFAPattern.get(null));
    }
}
