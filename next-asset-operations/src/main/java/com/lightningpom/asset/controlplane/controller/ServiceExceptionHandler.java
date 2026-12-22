package com.lightningpom.asset.controlplane.controller;

import com.lightningpom.core.service.ServiceRejectedException;
import com.lightningpom.platform.controlplane.error.ErrorView;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The service domain's HTTP refusal mappings, split out of the former monolithic advice so each
 * domain's status decisions live together. Consulted ahead of the base advice (which keeps the cross-domain
 * grouped handlers, the transport errors and the catch-all); every code is still a string literal the contract
 * generator reads.
 */
@RestControllerAdvice
@Order(0)
public class ServiceExceptionHandler {

    /**
     * The agent refused a service frame: a stale or reused definition version, an action for a definition it
     * never got, or a machine that cannot run processes. 409 because the row and the machine disagree, and the
     * operator's next step is to re-read the service or bring the agent up to date - retrying the same request
     * changes neither.
     */
    @ExceptionHandler(ServiceRejectedException.class)
    ResponseEntity<ErrorView> serviceRejected(ServiceRejectedException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "SERVICE_REJECTED"));
    }
}
