package com.lightningpom.gateway.controlplane.controller;

import com.lightningpom.platform.controlplane.error.ErrorView;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * The edge's own answer for a path no service owns.
 *
 * <p>The shell resolver deliberately serves nothing under {@code /api/}, so an unknown API path reaches the
 * container rather than a controller. Left alone the answer is whatever the container renders - Boot's own
 * document in a real process, an empty body under MockMvc - and neither is the two-field shape every other
 * refusal uses. A client that branches on {@code code} would have to special-case "empty" as "unknown".
 *
 * <p>This lives at the gateway because the split moved the domain exception mappers into the services: the
 * owner of a route answers for a route it has, and the edge is what answers for one nobody has. The message
 * and code are the contract's, shared with the domain mapper through {@link ErrorView}.
 */
@RestControllerAdvice
public class EdgeApiExceptionHandler {

    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ErrorView> unknownApiPath() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView("no such API route", "UNKNOWN_PATH"));
    }
}
