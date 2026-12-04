package amirz.dngprocessor.params;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LooksTest {
    @Test
    public void everyLookMatchesItself() {
        for (int look = 0; look < Looks.COUNT; look++) {
            EditSettings settings = new EditSettings();
            Looks.apply(look, settings);
            assertEquals(look, Looks.match(settings));
        }
    }

    @Test
    public void everyLookHasAtMostOneSpectralBase() {
        for (int look = 0; look < Looks.COUNT; look++) {
            EditSettings settings = new EditSettings();
            Looks.apply(look, settings);
            assertTrue(settings.base >= Base.NONE && settings.base < Base.COUNT);
            assertFalse(Base.isFilm(settings.base) && Base.isChannel(settings.base));
        }
    }

    @Test
    public void editingAnyControlMakesTheLookCustom() {
        EditSettings settings = new EditSettings();
        Looks.apply(Looks.PORTRA_DAYLIGHT, settings);
        settings.saturationMap[0] += 0.01f;
        assertEquals(-1, Looks.match(settings));
    }

    @Test
    public void naturalIsTheDefaultSettings() {
        EditSettings settings = new EditSettings();
        Looks.apply(Looks.NATURAL, settings);
        // v5Baseline() is the same neutral state; comparing against a fresh
        // EditSettings keeps this JVM test free of Android preference classes.
        assertTrue(new EditSettings().sameLook(settings));
    }
}
