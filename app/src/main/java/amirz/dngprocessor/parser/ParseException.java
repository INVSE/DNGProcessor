package amirz.dngprocessor.parser;

/**
 * Thrown when a DNG file cannot be parsed, or when its image data is malformed.
 *
 * <p>This is a {@link RuntimeException} so the parser stays callable from the
 * service without checked-exception plumbing. Callers are expected to catch it
 * and report a conversion failure; it must never be swallowed into placeholder
 * image data.</p>
 */
class ParseException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    ParseException(String message) {
        super(message);
    }
}
