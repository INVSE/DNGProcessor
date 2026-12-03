package amirz.dngprocessor.util;

import android.content.Context;
import android.content.res.Configuration;

import java.util.Locale;

import amirz.dngprocessor.R;

/**
 * Applies the user-selected interface language without changing persisted preference keys.
 *
 * <p>The selected value is stored in the same SharedPreferences file as the rest of the settings and
 * is read as a resource key that is marked {@code translatable="false"}. Activities and services call
 * {@link #wrap(Context)} from {@code attachBaseContext}, so both the settings UI and foreground
 * notification use the chosen locale.</p>
 */
public final class LocaleHelper {
    public static final String SYSTEM = "system";
    public static final String ENGLISH = "en";
    public static final String RUSSIAN = "ru";

    private LocaleHelper() {
    }

    private static int sGeneration;

    /**
     * Process-wide counter bumped when the language changes. Activities compare
     * it in onResume and recreate themselves, so the darkroom behind the settings
     * screen picks up the new locale too.
     */
    public static int generation() {
        return sGeneration;
    }

    public static String getLanguage(Context context) {
        String language = Utilities.prefs(context)
                .getString(context.getString(R.string.pref_language), SYSTEM);
        return isSupported(language) ? language : SYSTEM;
    }

    public static void setLanguage(Context context, String language) {
        if (!isSupported(language)) {
            language = SYSTEM;
        }
        Utilities.prefs(context).edit()
                .putString(context.getString(R.string.pref_language), language)
                .apply();
        sGeneration++;
    }

    /**
     * Returns a context whose resources use the selected language, or the original context when the
     * user follows the system locale.
     */
    public static Context wrap(Context context) {
        String language = getLanguage(context);
        if (SYSTEM.equals(language)) {
            return context;
        }

        Locale locale = localeFor(language);

        Configuration configuration = new Configuration(context.getResources().getConfiguration());
        configuration.setLocale(locale);
        configuration.setLayoutDirection(locale);
        return context.createConfigurationContext(configuration);
    }

    private static boolean isSupported(String language) {
        return SYSTEM.equals(language) || ENGLISH.equals(language) || RUSSIAN.equals(language);
    }

    private static Locale localeFor(String language) {
        return new Locale(language);
    }
}
