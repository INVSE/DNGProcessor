package amirz.dngprocessor.util;

import java.util.Locale;

/**
 * Pure filename normalisation for processed JPEGs.
 *
 * <p>Kept separate from {@link Path} so the naming rules can be tested on a JVM without Android's
 * external-storage and preference singletons. {@link Path#processedPath(String, String)} delegates
 * here and then joins the result with the output directory.</p>
 */
public final class OutputName {
    public static final String EXT_RAW = ".dng";
    public static final String EXT_JPG = ".jpg";
    public static final String EXT_JPG_SUFFIX = "_DNGP" + EXT_JPG;

    private OutputName() {
    }

    /**
     * Returns the output file name for a provider-supplied input name.
     *
     * @param name   display name from the content provider; may be null or empty.
     * @param suffix whether the {@code _DNGP} suffix option is enabled.
     */
    public static String processed(String name, boolean suffix) {
        return processed(name, suffix, "");
    }

    /**
     * Returns the output file name for a provider-supplied input name.
     *
     * @param name     display name from the content provider; may be null or empty.
     * @param suffix   whether the {@code _DNGP} suffix option is enabled.
     * @param filmTag  film-stock tag such as {@code Portra400}; empty for none.
     */
    public static String processed(String name, boolean suffix, String filmTag) {
        if (name == null || name.isEmpty()) {
            name = "image";
        }
        // Never allow a provider-supplied name to escape the output directory.
        name = name.replace('/', '_').replace('\\', '_');
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(EXT_RAW)) {
            String base = name.substring(0, name.length() - EXT_RAW.length());
            StringBuilder result = new StringBuilder(base);
            if (suffix) {
                result.append("_DNGP");
            }
            if (filmTag != null && !filmTag.isEmpty()) {
                result.append('_').append(filmTag);
            }
            return result.append(EXT_JPG).toString();
        }
        if (!lower.endsWith(EXT_JPG)) {
            StringBuilder result = new StringBuilder(name);
            if (suffix) {
                result.append("_DNGP");
            }
            if (filmTag != null && !filmTag.isEmpty()) {
                result.append('_').append(filmTag);
            }
            return result.append(EXT_JPG).toString();
        }
        return name;
    }
}
