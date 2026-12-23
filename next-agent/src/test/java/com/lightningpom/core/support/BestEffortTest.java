package com.lightningpom.core.support;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class BestEffortTest {

    @Test
    void closeIgnoresNullAndLogsFailuresInsteadOfThrowing() {
        assertDoesNotThrow(() -> BestEffort.close(null, "absent resource"));
        AutoCloseable broken = () -> {
            throw new IOException("already closed");
        };
        assertDoesNotThrow(() -> BestEffort.close(broken, "broken resource"));
    }

    @Test
    void closeStillClosesAHealthyResource() {
        AtomicBoolean closed = new AtomicBoolean();
        BestEffort.close(() -> closed.set(true), "healthy resource");
        assertTrue(closed.get());
    }

    @Test
    void runExecutesTheActionAndSwallowsBothCheckedAndRuntimeFailures() {
        AtomicBoolean ran = new AtomicBoolean();
        BestEffort.run("record something", () -> ran.set(true));
        assertTrue(ran.get());

        assertDoesNotThrow(() -> BestEffort.run("checked failure", () -> {
            throw new IOException("gone");
        }));
        assertDoesNotThrow(() -> BestEffort.run("runtime failure", () -> {
            throw new IllegalStateException("broken");
        }));
    }
}
