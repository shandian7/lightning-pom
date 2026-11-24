package com.lightningpom.protocol;

/**
 * Text checks the wire records share.
 *
 * <p>A Java string can hold half of a surrogate pair, which UTF-8 cannot encode. A record built by hand from
 * an engine frame or a terminal paste is refused here, where the field can still be named, rather than at the
 * transport, where the failure would be a frame nobody can read.
 */
final class WireText {

    private WireText() {}

    /** Rejects unpaired surrogates, naming the field that carried one. */
    static String requireWellFormed(String text, String field) {
        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            if (Character.isHighSurrogate(current)) {
                if (index + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(index + 1))) {
                    throw new IllegalArgumentException(field + " contains an unpaired high surrogate at " + index);
                }
                index++;
            } else if (Character.isLowSurrogate(current)) {
                throw new IllegalArgumentException(field + " contains an unpaired low surrogate at " + index);
            }
        }
        return text;
    }

    /** A NUL cannot travel through the engine's argv or its user field. */
    static String requireNoNul(String text, String field) {
        int nul = text.indexOf('\0');
        if (nul >= 0) {
            throw new IllegalArgumentException(field + " contains a NUL at " + nul);
        }
        return text;
    }

    /** A user is one name, never a line of its own; control characters are not part of the engine's syntax. */
    static String requireNoControl(String text, String field) {
        for (int index = 0; index < text.length(); index++) {
            if (Character.isISOControl(text.charAt(index))) {
                throw new IllegalArgumentException(field + " contains a control character at " + index);
            }
        }
        return text;
    }
}
