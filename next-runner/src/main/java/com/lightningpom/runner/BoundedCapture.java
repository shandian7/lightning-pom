package com.lightningpom.runner;

/**
 * A bounded tail of a build client's output. The code that names the failure is at the end of the output, so
 * the tail is what must survive: the first sixteen kibibytes of a long checkout's progress lines tell us
 * nothing. Synchronized because the pump thread appends while the runner reads the text.
 */
final class BoundedCapture {

    private static final int MAX_CHARS = 16_384;

    private final StringBuilder text = new StringBuilder();

    synchronized void append(char[] buffer, int offset, int length) {
        text.append(buffer, offset, length);
        int excess = text.length() - MAX_CHARS;
        if (excess > 0) {
            text.delete(0, excess);
        }
    }

    synchronized String text() {
        return text.toString();
    }
}
