package com.lightningpom.ai.core.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.lightningpom.core.ai.AiCatalogConflictException;
import com.lightningpom.core.ai.AiCatalogException;
import org.junit.jupiter.api.Test;

/**
 * The two catalog refusals, and the two places they are mapped from.
 *
 * <p>Both carry a message only - the handler decides the status from the type. What a caller can get wrong is
 * the cause: {@link AiCatalogConflictException} accepts one, and dropping it would hide the constraint violation
 * behind a sentence about the row.
 */
class AiCatalogExceptionsTest {

    @Test
    void keepsTheMessageAndTheCauseItWasGiven() {
        RuntimeException cause = new RuntimeException("duplicate key");
        AiCatalogConflictException conflict = new AiCatalogConflictException("the provider key is taken", cause);
        assertEquals("the provider key is taken", conflict.getMessage());
        assertSame(cause, conflict.getCause());

        AiCatalogException missing = new AiCatalogException("no such model");
        assertEquals("no such model", missing.getMessage());
        assertEquals(null, missing.getCause());
    }
}
