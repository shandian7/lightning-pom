package com.lightningpom.observability.controlplane.controller;

import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.alert.AlertChannelNotFoundException;
import com.lightningpom.core.alert.AlertChannelTakenException;
import com.lightningpom.core.alert.AlertDeliveryNotFoundException;
import com.lightningpom.core.alert.AlertRuleNotFoundException;
import com.lightningpom.core.alert.AlertRuleTakenException;
import com.lightningpom.platform.controlplane.error.ErrorView;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * This service's own answers for the refusals its use cases raise.
 *
 * <p>Every other service grew its advice with its controllers; this one predates the split and inherited none,
 * so a delete that found nothing escaped as a container 500 while the contract says the same thing a browser
 * reading an empty page expects - 404, two fields, no stack. The codes are the contract's; the message is the
 * use case's, which already knows how to say "no such channel" without explaining the store.
 */
@RestControllerAdvice
@Order(0)
public class ObservabilityExceptionHandler {

    @ExceptionHandler({
        AgentNotFoundException.class,
        AlertChannelNotFoundException.class,
        AlertRuleNotFoundException.class,
        AlertDeliveryNotFoundException.class
    })
    public ResponseEntity<ErrorView> noSuchRow(RuntimeException refused) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView(refused.getMessage(), "NOT_FOUND"));
    }

    @ExceptionHandler({AlertChannelTakenException.class, AlertRuleTakenException.class})
    public ResponseEntity<ErrorView> nameTaken(RuntimeException refused) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(refused.getMessage(), "NAME_TAKEN"));
    }
}
