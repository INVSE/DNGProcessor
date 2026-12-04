package amirz.dngprocessor.params;

import org.junit.Test;

import amirz.dngprocessor.Preferences;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BaseTest {
    @Test
    public void filmAndChannelIdsRoundTrip() {
        for (int film = 1; film <= 3; film++) {
            int base = Base.fromFilm(film);
            assertTrue(Base.isFilm(base));
            assertFalse(Base.isChannel(base));
            assertEquals(film, Base.filmProfile(base));
        }
        for (int channel = 1; channel <= 3; channel++) {
            int base = Base.fromChannel(channel);
            assertTrue(Base.isChannel(base));
            assertFalse(Base.isFilm(base));
            assertEquals(channel, Base.channelMix(base));
        }
    }

    @Test
    public void noneIsNeitherFilmNorChannel() {
        assertEquals(Base.NONE, Base.fromFilm(0));
        assertEquals(Base.NONE, Base.fromChannel(0));
        assertFalse(Base.isFilm(Base.NONE));
        assertFalse(Base.isChannel(Base.NONE));
    }

    @Test
    public void filmIdsMatchTheShaderAndPreferences() {
        assertEquals(Preferences.FilmProfile.Portra400.ordinal(), Base.PORTRA);
        assertEquals(Preferences.FilmProfile.Velvia50.ordinal(), Base.VELVIA);
        assertEquals(Preferences.FilmProfile.HP5Plus.ordinal(), Base.HP5);
        assertEquals(ChannelMix.AEROCHROME, Base.channelMix(Base.AEROCHROME));
        assertEquals(ChannelMix.IR_COLOR, Base.channelMix(Base.IR_COLOR));
        assertEquals(ChannelMix.IR_MONO, Base.channelMix(Base.IR_MONO));
    }

    @Test
    public void unknownValuesFallBackToNone() {
        assertEquals(Base.NONE, Base.fromFilm(-1));
        assertEquals(Base.NONE, Base.fromFilm(99));
        assertEquals(Base.NONE, Base.fromChannel(9));
        assertEquals(0, Base.filmProfile(99));
        assertEquals(0, Base.channelMix(99));
    }
}
