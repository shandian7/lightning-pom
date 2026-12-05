package com.lightningpom.controlplane.mcp;

import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.security.Principal;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The MCP door. A valid self-attesting token is matched against its active {@code mcp_client} row and becomes a
 * principal carrying that row's role in its own tenant; an invalid, revoked or mismatched token ends the request
 * here with the project's JSON error shape instead of reaching any tool.
 */
public final class McpTokenFilter extends OncePerRequestFilter {

    public static final String PATH = "/api/v1/mcp";
    public static final String CLIENT_ATTRIBUTE = McpTokenFilter.class.getName() + ".clientId";

    private final McpClientService clients;
    private final CredentialKeyring keyring;
    private final Clock clock;

    public McpTokenFilter(McpClientService clients, CredentialKeyring keyring, Clock clock) {
        this.clients = clients;
        this.keyring = keyring;
        this.clock = clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !PATH.equals(request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        String token = header != null && header.startsWith("Bearer ") ? header.substring(7) : null;
        McpToken.Identity identity;
        try {
            identity = McpToken.verify(keyring, token, clock.instant());
        } catch (IllegalArgumentException refused) {
            refuse(response);
            return;
        }
        var client = clients.authenticate(identity, token);
        if (client.isEmpty()) {
            refuse(response);
            return;
        }
        UUID principalId = UUID.nameUUIDFromBytes(
                ("mcp:" + identity.tenant() + ":" + identity.clientId()).getBytes(StandardCharsets.UTF_8));
        Principal principal = new Principal(
                principalId.toString(), identity.tenant(), Set.of(client.get().role()));
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        principal,
                        null,
                        List.of(new SimpleGrantedAuthority(
                                "ROLE_" + client.get().role().name()))));
        request.setAttribute(CLIENT_ATTRIBUTE, identity.clientId());
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static void refuse(HttpServletResponse response) throws IOException {
        response.setStatus(401);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"error\":\"MCP token refused\",\"code\":\"MCP_TOKEN_REFUSED\"}");
    }
}
