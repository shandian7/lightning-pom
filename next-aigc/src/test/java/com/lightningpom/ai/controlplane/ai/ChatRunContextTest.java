package com.lightningpom.ai.controlplane.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ChatRunContextTest {

    @Test
    void cancellationIsIdempotentAndClosesHandlesRegisteredAfterCancellation() {
        ChatRunContext run = new ChatRunContext("run-1");
        AtomicInteger closes = new AtomicInteger();
        AutoCloseable handle = closes::incrementAndGet;
        run.registerCancellation(handle);
        run.cancel();
        run.cancel();
        run.registerCancellation(handle);
        assertTrue(run.cancelled());
        assertEquals(2, closes.get());
    }

    @Test
    void finishClosesResourcesWithoutMarkingCancelled() {
        ChatRunContext run = new ChatRunContext("run-2");
        AtomicInteger closes = new AtomicInteger();
        run.registerCancellation(closes::incrementAndGet);
        run.finish();
        run.finish();
        assertEquals(1, closes.get());
        assertTrue(!run.cancelled());
        assertTrue(run.finished());
    }
}
