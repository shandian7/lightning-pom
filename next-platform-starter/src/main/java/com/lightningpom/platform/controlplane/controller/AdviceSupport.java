/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.platform.controlplane.controller;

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
 * The logging and refusal-mapping helpers the domain advice classes share. They lived in the monolithic
 * advice; splitting the handlers by domain moved these here so every advice maps a protocol refusal and logs
 * a request line the same way. Public so services whose advice classes live in their own packages can share the same refusal mapping and request line instead of keeping a drifting copy.
 */
public final class AdviceSupport {

    private static final Logger log = LoggerFactory.getLogger(AdviceSupport.class);

    private AdviceSupport() {}

    public static ResponseEntity<ErrorView> refusedTo(String what, ErrorCode code, String message) {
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
    public static String requestLine() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            return request.getMethod() + " " + request.getRequestURI();
        }
        return "an unbound context";
    }

    /** The same discipline the response bodies follow: bounded, and stripped of control characters. */
    public static String boundedForLog(String text) {
        if (text == null) {
            return "";
        }
        String cleaned = text.replaceAll("\\p{Cntrl}", " ");
        return cleaned.length() <= 160 ? cleaned : cleaned.substring(0, 160) + "...";
    }

    public static HttpStatus statusOf(ErrorCode code) {
        return switch (code) {
            case TIMEOUT -> HttpStatus.GATEWAY_TIMEOUT;
            case NOT_FOUND, NO_SUCH_FILE -> HttpStatus.NOT_FOUND;
            case CONFLICT, CANCELLED -> HttpStatus.CONFLICT;
            case RATE_LIMITED -> HttpStatus.TOO_MANY_REQUESTS;
            case TOO_LARGE -> HttpStatus.CONTENT_TOO_LARGE;
            case INTERNAL -> HttpStatus.BAD_GATEWAY;
            default -> HttpStatus.BAD_REQUEST;
        };
    }
}
