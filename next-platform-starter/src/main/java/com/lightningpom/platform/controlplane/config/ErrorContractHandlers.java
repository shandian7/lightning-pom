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
package com.lightningpom.platform.controlplane.config;

import com.lightningpom.platform.controlplane.error.ErrorView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The two answers the filter chain gives before a controller is reached, written in the shape
 * {@code docs/API.md} already promises: one field, {@code {"error": ...}}, status-carrying semantics.
 *
 * <p>These two paths used to be the contract's exception. An unauthenticated API call got
 * a bare 401 from {@code HttpStatusEntryPoint} and a write without a CSRF token got Boot's default
 * {@code {"timestamp","status","error","path"}} - both measured by starting the packaged control plane
 * (both readings are in the delivery record). A client that renders {@code err.error} would show an
 * empty box on exactly the request its first screen makes, which is why this is a behaviour change and
 * not a cosmetic one: the answer a user is most likely to see first is the one that changed.
 *
 * <p>The body is produced by the same record the advice uses ({@link ErrorView}),
 * so "the contract has one error shape" has one owner rather than two files that were written to
 * agree. The mapper here is a plain {@link JsonMapper}, not the one Spring configured for the
 * converters: nothing on this path needs a view, a date format, or a polymorphic type. That choice is
 * guarded rather than assumed - {@code ErrorContractHandlerTest} compares the bytes this class writes
 * with what the advice returns for the same message, so a configuration the converters grow that this
 * path lacks goes red instead of quietly splitting the shape in two.
 */
@Component
public class ErrorContractHandlers implements AuthenticationEntryPoint, AccessDeniedHandler {

    /** 401: nothing about the account is known, so nothing about it is said. */
    public static final String NOT_SIGNED_IN = "not signed in";

    /**
     * 403 from the chain, CSRF flavour. Naming the endpoint is the whole point: signing in is itself a
     * write, so a client that posts credentials before it has a token hits this and has no way to
     * infer the fix from a status code alone.
     */
    public static final String CSRF_REQUIRED = "a CSRF token is required for this write; take one from"
            + " GET /api/v1/csrf first - signing in counts as a write";

    /**
     * 403 from the chain that was not CSRF. Refusals raised by a use case carry the action name and
     * arrive at the advice instead; reaching this text means the decision was made by the filter chain,
     * and saying so is more true than inventing an action name here.
     */
    public static final String DENIED_BY_CHAIN = "this session may not do that here";

    /** The tenant the caller stands in has been suspended; the client should offer switching to another
     *  ACTIVE tenant (or signing out), not retry this one. */
    public static final String TENANT_SUSPENDED = "this tenant is suspended";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException {
        write(response, HttpStatus.UNAUTHORIZED, NOT_SIGNED_IN, "NOT_SIGNED_IN");
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException exception)
            throws IOException {
        write(
                response,
                HttpStatus.FORBIDDEN,
                exception instanceof CsrfException ? CSRF_REQUIRED : DENIED_BY_CHAIN,
                exception instanceof CsrfException ? "CSRF_REQUIRED" : "FORBIDDEN");
    }

    /** Writes the suspended-tenant refusal through the same ErrorView shape as every other error path. */
    public static void writeTenantSuspended(HttpServletResponse response) throws IOException {
        write(response, HttpStatus.FORBIDDEN, TENANT_SUSPENDED, "TENANT_SUSPENDED");
    }

    /** 429 from the internal door when a caller exceeds its per-minute ceiling. */
    public void rateLimited(HttpServletResponse response) throws IOException {
        write(response, HttpStatus.TOO_MANY_REQUESTS, "too many internal calls; retry shortly", "RATE_LIMITED");
    }

    private static void write(HttpServletResponse response, HttpStatus status, String message, String code)
            throws IOException {
        // A response that has already begun carrying a controller's answer must not be overwritten:
        // setting a status after commit would be silently ignored and the body would be half-written.
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(status.value());
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(JSON.writeValueAsString(new ErrorView(message, code)));
    }
}
