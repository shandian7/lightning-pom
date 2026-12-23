package com.lightningpom.platform.controlplane.security;

import com.lightningpom.platform.controlplane.config.ErrorContractHandlers;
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
 * <p>The comparison is constant-time, and an unset or blank token disables the door. That default keeps the
 * standalone delivery and the test suites working without a shared secret, and it means an upgrade cannot
 * silently publish a door nobody configured - a cluster deployment must set the property on every peer to
 * take effect. The token never enters a session, a database row or an audit event.
 */
public final class InternalServiceTokenFilter extends OncePerRequestFilter {

    private final byte[] expected;
    private final ErrorContractHandlers errorContract;

    /** A dedicated header keeps the service token apart from an MCP client's Bearer token on the same call. */
    public static final String HEADER = "X-LightningPom-Service-Token";

    public InternalServiceTokenFilter(String token, ErrorContractHandlers errorContract) {
        this.expected = token == null || token.isBlank() ? null : token.getBytes(StandardCharsets.UTF_8);
        this.errorContract = errorContract;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return expected == null || !request.getRequestURI().startsWith("/internal/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(HEADER);
        if (header == null || !MessageDigest.isEqual(expected, header.getBytes(StandardCharsets.UTF_8))) {
            errorContract.commence(request, response, (AuthenticationException) null);
            return;
        }
        chain.doFilter(request, response);
    }
}
