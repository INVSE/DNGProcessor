package amirz.dngprocessor.parser;

import android.support.annotation.StringRes;

/**
 * Thrown when a DNG file cannot be parsed, or when its image data is malformed.
 *
 * <p>This is a {@link RuntimeException} so the parser stays callable from the
 * service without checked-exception plumbing. Callers are expected to catch it
 * and report a conversion failure; it must never be swallowed into placeholder
 * image data.</p>
 */
public class ParseException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final int messageResId;

    ParseException(String message) {
        super(message);
        messageResId = 0;
    }

    ParseException(@StringRes int messageResId, String message) {
        super(message);
        this.messageResId = messageResId;
    }

    /**
     * Localized message for the user, or 0 when only the technical
     * {@link #getMessage()} text exists.
     */
    public int getMessageResId() {
        return messageResId;
    }
}
