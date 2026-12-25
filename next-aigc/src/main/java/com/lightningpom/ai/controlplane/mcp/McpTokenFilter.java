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
package com.lightningpom.ai.controlplane.mcp;

import com.lightningpom.controlplane.mcp.McpClientService;
import com.lightningpom.controlplane.mcp.McpToken;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.mcp.McpClient;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.security.RolePolicy;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.LinkedHashSet;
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
 *
 * <p>The token names a role, not a permission snapshot. Binding the role alone would leave
 * {@code PermissionContext} empty and the authorizer would fall back to the legacy tenant-wide table, so the
 * filter resolves the creator's current snapshot instead and narrows it by the token's role. A client therefore
 * never reaches further than the person who minted it, and a role revoked from that person takes effect on the
 * next MCP request.
 */
public final class McpTokenFilter extends OncePerRequestFilter {

    public static final String PATH = "/api/v1/mcp";
    public static final String CLIENT_ATTRIBUTE = McpTokenFilter.class.getName() + ".clientId";

    private final McpClientService clients;
    private final CredentialKeyring keyring;
    private final Clock clock;
    private final PermissionResolver permissions;

    public McpTokenFilter(
            McpClientService clients, CredentialKeyring keyring, Clock clock, PermissionResolver permissions) {
        this.clients = clients;
        this.keyring = keyring;
        this.clock = clock;
        this.permissions = permissions;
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
        PermissionSnapshot snapshot = snapshotFor(client.get());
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
            // The binding ends when the chain returns or throws; no finally block and nothing to restore.
            PermissionContext.callChecked(snapshot, () -> {
                chain.doFilter(request, response);
                return null;
            });
        } catch (ServletException | IOException documented) {
            throw documented;
        } catch (Exception unexpected) {
            throw new IllegalStateException("the MCP filter chain failed unexpectedly", unexpected);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    /**
     * The creator's effective permissions narrowed to what the token's role grants. A managed creator with no
     * roles left gets an empty snapshot - never {@code null}, because {@code null} is the authorizer's signal to
     * fall back to the static tenant-wide table. An unmanaged membership is the same upgrade window
     * {@code PermissionContextFilter} keeps: the token role is the only legacy grant this door can reconstruct,
     * and registration refused one the creator could not hold at minting time.
     */
    private PermissionSnapshot snapshotFor(McpClient client) {
        PermissionSnapshot creator = permissions.resolve(client.tenant(), client.createdBy());
        if (creator.roles().isEmpty() && !permissions.isManaged(client.tenant(), client.createdBy())) {
            return RolePolicy.legacySnapshot(
                    new Principal(client.createdBy(), client.tenant(), Set.of(client.role())), false);
        }
        Set<Action> actions = new LinkedHashSet<>(creator.actions());
        actions.retainAll(RoleBasedAuthorizer.grantsOf(client.role()));
        return new PermissionSnapshot(
                actions, creator.menus(), creator.buttons(), creator.scopes(), false, creator.roles());
    }

    private static void refuse(HttpServletResponse response) throws IOException {
        response.setStatus(401);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"error\":\"MCP token refused\",\"code\":\"MCP_TOKEN_REFUSED\"}");
    }
}
