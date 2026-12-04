package amirz.dngprocessor.params;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PunchTest {
    @Test
    public void stepsAreMonotonic() {
        for (int punch = 1; punch < Punch.COUNT; punch++) {
            assertTrue(Punch.sharpen(punch) > Punch.sharpen(punch - 1));
            assertTrue(Punch.histogram(punch) > Punch.histogram(punch - 1));
        }
    }

    @Test
    public void localContrastStaysOffInEveryStep() {
        for (int punch = 0; punch < Punch.COUNT; punch++) {
            assertFalse(Punch.lce(punch));
        }
    }

    @Test
    public void legacyModesMapOntoTheMacro() {
        assertEquals(Punch.OFF, Punch.fromLegacy(0, false));
        assertEquals(Punch.STANDARD, Punch.fromLegacy(1, false));
        assertEquals(Punch.STANDARD, Punch.fromLegacy(1, true));
        assertEquals(Punch.STRONG, Punch.fromLegacy(2, false));
        assertEquals(Punch.STRONG, Punch.fromLegacy(2, true));
    }
}
