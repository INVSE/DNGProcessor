package amirz.dngprocessor.params;

import org.junit.Test;

import amirz.dngprocessor.Preferences;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class ProcessParamsTest {
    @Test
    public void freshParamsAreNeutral() {
        ProcessParams params = new ProcessParams();
        assertEquals(0, params.denoiseFactor);
        assertEquals(0f, params.satLimit, 0f);
        assertFalse(params.lce);
        assertEquals(0, params.filmProfile);
    }

    @Test
    public void filmProfileIdsMatchTheOutputShader() {
        // The v5 output shader hard-codes these ids; reordering the enum would
        // silently select a different film look.
        assertEquals(0, Preferences.FilmProfile.Off.ordinal());
        assertEquals(1, Preferences.FilmProfile.Portra400.ordinal());
        assertEquals(2, Preferences.FilmProfile.Velvia50.ordinal());
        assertEquals(3, Preferences.FilmProfile.HP5Plus.ordinal());
    }
}
