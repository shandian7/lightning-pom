package com.lightningpom.controlplane.controller;

import com.lightningpom.controlplane.error.ErrorView;
import com.lightningpom.core.port.CommandAbortRefusedException;
import com.lightningpom.core.port.FileTransferRejectedException;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The command domain's HTTP refusal mappings, split out of the former monolithic advice so each
 * domain's status decisions live together. Consulted ahead of the base advice (which keeps the cross-domain
 * grouped handlers, the transport errors and the catch-all); every code is still a string literal the contract
 * generator reads.
 */
@RestControllerAdvice
@Order(0)
public class CommandExceptionHandler {

    /**
     * An abort this platform cannot deliver: the agent never advertised the capability, or the command was
     * dispatched by another instance. Both are the caller's answer to read, not a 500 - the second one is the
     * documented limit of aborting without a command ledger.
     */
    @ExceptionHandler(CommandAbortRefusedException.class)
    public ResponseEntity<ErrorView> abortRefused(CommandAbortRefusedException e) {
        return AdviceSupport.refusedTo("abort", e.code(), e.getMessage());
    }

    @ExceptionHandler(FileTransferRejectedException.class)
    public ResponseEntity<ErrorView> refused(FileTransferRejectedException e) {
        return AdviceSupport.refusedTo("transfer", e.code(), e.getMessage());
    }
}
