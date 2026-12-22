package com.lightningpom.asset.controlplane.docker;

import com.lightningpom.core.port.DockerExec;

/** Best-effort handle close and UTF-8 byte counting for {@link DockerExecRegistry}. */
final class DockerExecSupport {

    private DockerExecSupport() {}

    static void closeQuietly(DockerExec handle) {
        if (handle == null) {
            return;
        }
        try {
            handle.close();
        } catch (RuntimeException bestEffortFailure) {
            // swallow: close() is documented never to throw; this only keeps the caller's thread alive if an adapter
            // breaks that promise. There is no caller that could act on a second failure here.
            System.getLogger(DockerExecSupport.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /**
     * The UTF-8 length without materializing the bytes: this runs on the agent session's reader thread for
     * every chunk, and a counting loop allocates nothing where {@code getBytes} allocated a full copy of
     * every chunk only to throw the bytes away.
     */
    static int utf8Length(String text) {
        int bytes = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x80) {
                bytes += 1;
            } else if (c < 0x800) {
                bytes += 2;
            } else if (Character.isSurrogate(c)
                    && i + 1 < text.length()
                    && Character.isHighSurrogate(c)
                    && Character.isLowSurrogate(text.charAt(i + 1))) {
                bytes += 4;
                i++;
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }
}
