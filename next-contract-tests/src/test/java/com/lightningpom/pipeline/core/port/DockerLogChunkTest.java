package com.lightningpom.pipeline.core.port;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.port.DockerDaemon;
import org.junit.jupiter.api.Test;

/**
 * The port's log chunk is a value object, and its only refusal is the one every consumer would otherwise have
 * to repeat: an empty frame is not a line of logs, and a null is not text.
 */
class DockerLogChunkTest {

    @Test
    void aChunkCarriesNonEmptyText() {
        assertEquals("hello\n", new DockerDaemon.LogChunk("hello\n").text());

        assertThrows(NullPointerException.class, () -> new DockerDaemon.LogChunk(null));
        assertThrows(IllegalArgumentException.class, () -> new DockerDaemon.LogChunk(""));
    }
}
