package amirz.dngprocessor.params;

/**
 * The single spectral base of a look: none, one film profile, or one channel
 * mix. The value encodes both the family and the id, so a look cannot select
 * Portra and Aerochrome at the same time. That makes the invalid combination
 * unrepresentable instead of merely discouraged by the UI.
 *
 * <p>The film ids intentionally match {@code Preferences.FilmProfile.ordinal()}
 * and the channel ids match {@link ChannelMix}. Keep them in sync.</p>
 */
public final class Base {
    public static final int NONE = 0;
    public static final int PORTRA = 1;
    public static final int VELVIA = 2;
    public static final int HP5 = 3;
    public static final int AEROCHROME = 4;
    public static final int IR_COLOR = 5;
    public static final int IR_MONO = 6;
    public static final int COUNT = 7;

    private Base() {
    }

    public static boolean isFilm(int base) {
        return base >= PORTRA && base <= HP5;
    }

    public static boolean isChannel(int base) {
        return base >= AEROCHROME && base <= IR_MONO;
    }

    public static int filmProfile(int base) {
        return isFilm(base) ? base : 0;
    }

    public static int channelMix(int base) {
        return isChannel(base)
                ? base - AEROCHROME + ChannelMix.AEROCHROME
                : ChannelMix.OFF;
    }

    public static int fromFilm(int filmProfile) {
        return filmProfile >= PORTRA && filmProfile <= HP5 ? filmProfile : NONE;
    }

    public static int fromChannel(int channelMix) {
        return channelMix >= ChannelMix.AEROCHROME && channelMix <= ChannelMix.IR_MONO
                ? AEROCHROME + channelMix - ChannelMix.AEROCHROME
                : NONE;
    }
}
