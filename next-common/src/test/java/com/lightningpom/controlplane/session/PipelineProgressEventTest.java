package com.lightningpom.controlplane.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class PipelineProgressEventTest {
    @Test
    void namesTheExecutionResultThatWokeThePipeline() {
        PipelineProgressEvent event = new PipelineProgressEvent("BUILD:run-1");

        assertEquals("BUILD:run-1", event.source());
    }

    @Test
    void refusesABlankSource() {
        assertThrows(IllegalArgumentException.class, () -> new PipelineProgressEvent(" "));
    }
}
