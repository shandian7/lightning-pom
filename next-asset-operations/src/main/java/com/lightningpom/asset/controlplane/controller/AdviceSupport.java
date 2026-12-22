package com.lightningpom.asset.controlplane.controller;

import com.lightningpom.platform.controlplane.error.ErrorView;
import com.lightningpom.protocol.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * The logging and refusal-mapping helpers this service's advice classes share.
 *
 * <p>They live in the shared runtime's advice package, which is not visible from here, so this service keeps
 * its own copy: the same mapping and the same request line, so a refusal reads the same wherever it is
 * answered.
 */
public final class AdviceSupport {

    private static final Logger log = LoggerFactory.getLogger(AdviceSupport.class);

    private AdviceSupport() {}

    static ResponseEntity<ErrorView> refusedTo(String what, ErrorCode code, String message) {
        HttpStatus status = statusOf(code);
        String line = what + " refusal " + code + " maps to " + status.value() + " for " + requestLine() + ": "
                + boundedForLog(message);
        if (status.is5xxServerError()) {
            log.warn(line);
        } else {
            log.info(line);
        }
        return ResponseEntity.status(status).body(new ErrorView(code.name() + ": " + message, code.name()));
    }

    /**
     * The request the advice was answering, read from the bound context rather than a handler parameter:
     * the handler signatures stay shaped for their callers, and a unit test that builds the advice by
     * hand outside any request still logs, saying so instead of pretending.
     */
    static String requestLine() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            return request.getMethod() + " " + request.getRequestURI();
        }
        return "an unbound context";
    }

    /** The same discipline the response bodies follow: bounded, and stripped of control characters. */
    static String boundedForLog(String text) {
        if (text == null) {
            return "";
        }
        String cleaned = text.replaceAll("\\p{Cntrl}", " ");
        return cleaned.length() <= 160 ? cleaned : cleaned.substring(0, 160) + "...";
    }

    static HttpStatus statusOf(ErrorCode code) {
        return switch (code) {
            case TIMEOUT -> HttpStatus.GATEWAY_TIMEOUT;
            case NOT_FOUND, NO_SUCH_FILE -> HttpStatus.NOT_FOUND;
            case CONFLICT, CANCELLED -> HttpStatus.CONFLICT;
            case RATE_LIMITED -> HttpStatus.TOO_MANY_REQUESTS;
            case TOO_LARGE -> HttpStatus.PAYLOAD_TOO_LARGE;
            case INTERNAL -> HttpStatus.BAD_GATEWAY;
            default -> HttpStatus.BAD_REQUEST;
        };
    }
}
