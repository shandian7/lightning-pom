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
package com.lightningpom.platform.controlplane.security;

import com.lightningpom.platform.controlplane.config.ErrorContractHandlers;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The service-to-service door on {@code /internal/**}: a peer must present the deployment's shared bearer
 * token before any internal route runs.
 *
 * <p>Internal routes carry the calling service's authority in headers ({@link InternalCallers}), and those
 * headers are only as trustworthy as the network they arrive over. The token is the second half of that
 * contract: the headers say who the call stands for, the token says the caller is a peer. Both are needed;
 * a service on the cluster network cannot forge a peer identity simply by setting a header.
 *
 * <p>The comparison is constant-time against the current token and, during a rotation, the previous token.
 * An unset or blank pair disables the door. That default keeps the standalone delivery and the test suites
 * working without a shared secret, and it means an upgrade cannot silently publish a door nobody configured -
 * a cluster deployment fails fast at startup via {@link ClusterInternalTokenGuard} when the token is missing.
 * The token never enters a session, a database row or an audit event.
 */
public final class InternalServiceTokenFilter extends OncePerRequestFilter {

    private final byte[] expected;
    private final byte[] previous;
    private final ErrorContractHandlers errorContract;
    private final ControlPlaneMetrics metrics;

    /** A dedicated header keeps the service token apart from an MCP client's Bearer token on the same call. */
    public static final String HEADER = "X-LightningPom-Service-Token";

    public InternalServiceTokenFilter(String token, ErrorContractHandlers errorContract) {
        this(token, null, errorContract, ControlPlaneMetrics.unrecorded());
    }

    public InternalServiceTokenFilter(String token, String previousToken, ErrorContractHandlers errorContract) {
        this(token, previousToken, errorContract, ControlPlaneMetrics.unrecorded());
    }

    /**
     * Accepts either the current token or the previous one so a deployment can rotate the shared secret
     * without restarting every peer at the same instant. Clients always stamp {@code token}; servers accept
     * both until {@code previousToken} is cleared. The metrics recorder publishes accepted/rejected door
     * checks as the internal-call SLO signal (P1-9).
     */
    public InternalServiceTokenFilter(
            String token, String previousToken, ErrorContractHandlers errorContract, ControlPlaneMetrics metrics) {
        this.expected = bytes(token);
        this.previous = bytes(previousToken);
        this.errorContract = errorContract;
        this.metrics = metrics;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return (expected == null && previous == null)
                || !request.getRequestURI().startsWith("/internal/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(HEADER);
        byte[] presented = header == null ? new byte[0] : header.getBytes(StandardCharsets.UTF_8);
        if (!matches(expected, presented) && !matches(previous, presented)) {
            metrics.internalCall(false);
            errorContract.commence(request, response, (AuthenticationException) null);
            return;
        }
        metrics.internalCall(true);
        chain.doFilter(request, response);
    }

    private static byte[] bytes(String token) {
        return token == null || token.isBlank() ? null : token.getBytes(StandardCharsets.UTF_8);
    }

    private static boolean matches(byte[] secret, byte[] presented) {
        return secret != null && MessageDigest.isEqual(secret, presented);
    }
}
