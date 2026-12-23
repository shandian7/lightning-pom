package com.lightningpom.platform.controlplane.error;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * The refusal as a caller sees it.
 *
 * <p>The record is deliberately dumb - the handler that decided the status owns both fields. What a test can
 * hold is the invariant the javadoc promises: the code comes from the same decision as the prose, so the two
 * never disagree about which refusal this was.
 */
class ErrorViewTest {

    @Test
    void carriesTheProseAndTheCodeOfTheSameDecision() {
        ErrorView view = new ErrorView("the policy refused this command", "COMMAND_REFUSED");
        assertEquals("the policy refused this command", view.error());
        assertEquals("COMMAND_REFUSED", view.code());
    }

    @Test
    void keepsTheProtocolsOwnCodeWhenTheAgentAlreadyNamedIt() {
        ErrorView view = new ErrorView("the transfer was rejected", "FILE_TRANSFER_REJECTED");
        assertEquals("FILE_TRANSFER_REJECTED", view.code());
    }
}
