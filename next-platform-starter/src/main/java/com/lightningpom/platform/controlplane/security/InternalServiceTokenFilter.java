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

import com.lightningpom.core.port.InternalRequestSigner;
import com.lightningpom.platform.controlplane.config.ErrorContractHandlers;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The service-to-service door on {@code /internal/**}: a peer must present a short-lived signed token (or,
 * during a rolling upgrade, the legacy static token) before any internal route runs.
 *
 * <p>Internal routes carry the calling service's authority in headers ({@link InternalCallers}), and those
 * headers are only as trustworthy as the network they arrive over. The token is the second half of that
 * contract: the headers say who the call stands for, the token says the caller is a peer. A signed token
 * binds the caller's identity ({@code iss}), the owning service ({@code aud}), the exact request
 * ({@code METHOD /path}) and a short lifetime ({@code exp}); the verifier compares the signature in constant
 * time against the current and previous deployment keys, and checks every claim against the request it is
 * guarding. When {@code lightningpom.internal.peer-tokens} declares per-caller secrets, the key is chosen by
 * the token's issuer so one compromised caller cannot mint another caller's identity.
 *
 * <p>An unset or blank policy disables the door. That default keeps the standalone delivery and test suites
 * working without a shared secret, and a cluster deployment fails fast at startup via
 * {@link ClusterInternalTokenGuard} when the token is missing. The legacy raw token stays accepted unless
 * {@code lightningpom.internal.signed-only} is on, so services can roll without a simultaneous restart.
 * Accepted callers are recorded on the request ({@link #CALLER_ATTRIBUTE}); refusals are logged without any
 * token or secret and counted with their reason on the internal-call SLO meter.
 */
public final class InternalServiceTokenFilter extends OncePerRequestFilter {

    /** A dedicated header keeps the service token apart from an MCP client's Bearer token on the same call. */
    public static final String HEADER = InternalRequestSigner.HEADER;

    /** The verified caller identity for the rest of the request; "legacy" for a static-token caller. */
    public static final String CALLER_ATTRIBUTE = "lightningpom.internal.caller";

    private static final System.Logger LOG = System.getLogger(InternalServiceTokenFilter.class.getName());

    private final InternalDoorPolicy policy;
    private final String token;
    private final String previousToken;
    private final byte[] expected;
    private final byte[] previous;
    private final ErrorContractHandlers errorContract;
    private final ControlPlaneMetrics metrics;
    private final Clock clock;
    private final ConcurrentHashMap<String, RateWindow> rateWindows = new ConcurrentHashMap<>();

    public InternalServiceTokenFilter(String token, ErrorContractHandlers errorContract) {
        this(
                new InternalDoorPolicy(token, null, null, false, java.util.Map.of(), 0),
                errorContract,
                ControlPlaneMetrics.unrecorded());
    }

    public InternalServiceTokenFilter(String token, String previousToken, ErrorContractHandlers errorContract) {
        this(
                new InternalDoorPolicy(token, previousToken, null, false, java.util.Map.of(), 0),
                errorContract,
                ControlPlaneMetrics.unrecorded());
    }

    public InternalServiceTokenFilter(
            String token, String previousToken, ErrorContractHandlers errorContract, ControlPlaneMetrics metrics) {
        this(new InternalDoorPolicy(token, previousToken, null, false, java.util.Map.of(), 0), errorContract, metrics);
    }

    public InternalServiceTokenFilter(
            InternalDoorPolicy policy, ErrorContractHandlers errorContract, ControlPlaneMetrics metrics) {
        this(policy, errorContract, metrics, Clock.systemUTC());
    }

    public InternalServiceTokenFilter(
            InternalDoorPolicy policy, ErrorContractHandlers errorContract, ControlPlaneMetrics metrics, Clock clock) {
        this.policy = policy;
        this.token = policy.token();
        this.previousToken = policy.previousToken();
        this.expected = bytes(this.token);
        this.previous = bytes(this.previousToken);
        this.errorContract = errorContract;
        this.metrics = metrics;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !policy.gated() || !request.getRequestURI().startsWith("/internal/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Outcome outcome = authenticate(request.getHeader(HEADER), request);
        if (!outcome.accepted()) {
            metrics.internalCall(false);
            LOG.log(
                    System.Logger.Level.WARNING,
                    "internal call refused (" + outcome.reason() + "): " + request.getMethod() + " "
                            + request.getRequestURI());
            errorContract.commence(request, response, (AuthenticationException) null);
            return;
        }
        if (!allow(outcome.caller())) {
            metrics.internalCall(false);
            metrics.internalRateLimited();
            LOG.log(System.Logger.Level.WARNING, "internal call rate limited for caller " + outcome.caller());
            errorContract.rateLimited(response);
            return;
        }
        metrics.internalCall(true);
        request.setAttribute(CALLER_ATTRIBUTE, outcome.caller());
        chain.doFilter(request, response);
    }

    private Outcome authenticate(String presented, HttpServletRequest request) {
        if (presented == null || presented.isBlank()) {
            return Outcome.refused("missing");
        }
        if (InternalServiceTokens.looksSigned(presented)) {
            return authenticateSigned(presented, request);
        }
        if (policy.signedOnly()) {
            return Outcome.refused("signed_required");
        }
        byte[] bytes = presented.getBytes(StandardCharsets.UTF_8);
        if (matches(expected, bytes) || matches(previous, bytes)) {
            return Outcome.accepted("legacy");
        }
        return Outcome.refused("invalid_token");
    }

    private Outcome authenticateSigned(String presented, HttpServletRequest request) {
        if (policy.serviceName().isBlank()) {
            return Outcome.refused("signed_unsupported");
        }
        List<String> keys = signingKeysFor(presented);
        if (keys.isEmpty()) {
            return Outcome.refused("unknown_issuer");
        }
        String scope = request.getMethod().toUpperCase(Locale.ROOT) + " " + request.getRequestURI();
        InternalServiceTokens.Verification verification =
                InternalServiceTokens.verify(presented, keys, policy.serviceName(), scope, clock.instant());
        if (!verification.accepted()) {
            return Outcome.refused(verification.rejection().name().toLowerCase(Locale.ROOT));
        }
        return Outcome.accepted(verification.issuer());
    }

    private List<String> signingKeysFor(String presented) {
        if (!policy.peerTokens().isEmpty()) {
            String issuer = InternalServiceTokens.unverifiedIssuer(presented);
            String peer = issuer == null ? null : policy.peerTokens().get(issuer);
            return peer == null || peer.isBlank() ? List.of() : List.of(peer);
        }
        List<String> keys = new ArrayList<>(2);
        if (token != null) {
            keys.add(token);
        }
        if (previousToken != null) {
            keys.add(previousToken);
        }
        return keys;
    }

    private boolean allow(String caller) {
        int limit = policy.rateLimitPerMinute();
        if (limit <= 0) {
            return true;
        }
        long minute = clock.instant().getEpochSecond() / 60;
        RateWindow window = rateWindows.compute(
                caller,
                (key, current) -> current != null && current.minute == minute ? current : new RateWindow(minute));
        return window.count.incrementAndGet() <= limit;
    }

    private static byte[] bytes(String token) {
        return token == null || token.isBlank() ? null : token.getBytes(StandardCharsets.UTF_8);
    }

    private static boolean matches(byte[] secret, byte[] presented) {
        return secret != null && MessageDigest.isEqual(secret, presented);
    }

    private record Outcome(String caller, String reason) {
        static Outcome accepted(String caller) {
            return new Outcome(caller, null);
        }

        static Outcome refused(String reason) {
            return new Outcome(null, reason);
        }

        boolean accepted() {
            return caller != null;
        }
    }

    private static final class RateWindow {
        private final long minute;
        private final AtomicInteger count = new AtomicInteger();

        private RateWindow(long minute) {
            this.minute = minute;
        }
    }
}
