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
package com.lightningpom.gateway.controlplane;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lightningpom.core.security.Role;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;

/**
 * The precedence questions the frontend plan turns on, each answered against the assembled control plane
 * rather than by reading a comment about ordering.
 *
 * <p>What a shell that answers unknown paths can break is not exotic: an API client that mistypes a route
 * expects a 404 it can branch on and would get a page of HTML with a 200, and the machine's own endpoint would
 * be answered with a document instead of a handshake. Those two are the claims that matter most here, so both
 * are asked <em>signed in</em> - otherwise Spring Security answers 401 first and the test proves nothing about
 * the resolver.
 */
@AutoConfigureMockMvc
@Import(GatewayBoundaryAuth.TestAuth.class)
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=shell_admin",
            "lightningpom.security.bootstrap-admin-password=shell-secret-long"
        })
class SpaShellTest {

    private static final String DATABASE = "target/spa-shell-test-" + UUID.randomUUID() + ".db";
    private static final String SHELL_MARKER = "id=\"lightningpom-shell\"";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    /**
     * Two claims rather than one, because the container answers the root by <em>forwarding</em> it to the shell
     * file and MockMvc does not follow forwards: asking the root for a body would have been satisfied by a
     * response that never reaches the page. The forward is relative - {@code index.html}, not
     * {@code /index.html} - which is the kind of detail a comment gets wrong and an assertion does not.
     */
    @Test
    void theRootIsForwardedToTheShellFileWithoutAnyoneSignedIn() throws Exception {
        mvc.perform(get("/")).andExpect(status().isOk()).andExpect(MockMvcResultMatchers.forwardedUrl("index.html"));
    }

    @Test
    void theShellFileIsServedDirectlyToSomeoneWithNoSession() throws Exception {
        assertTrue(shellAt("/index.html"), "the shell itself is not reachable, so the root has nothing to show");
    }

    @Test
    void aClientRouteDeepLinkGetsTheShellInsteadOfANotFoundPage() throws Exception {
        mvc.perform(get("/tenants/members")).andExpect(status().isOk());

        assertTrue(shellAt("/tenants/members"), "refreshing a router path has to reach the app, not a 404");
    }

    /**
     * The other half of serving a shell: a file that really exists is served as itself. A fallback that
     * swallowed real assets would still make the page look alive while its bundle came back as HTML.
     */
    @Test
    void anAssetOnTheClasspathIsServedAsItselfNotAsTheShell() throws Exception {
        String asset = mvc.perform(get("/assets/shell.css"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertTrue(asset.contains("font-family"), "the asset on the classpath did not come back as itself");
        assertFalse(asset.contains(SHELL_MARKER), "the shell answered for an asset that exists on the classpath");
    }

    /**
     * A real controller route has to be answered as itself rather than by the {@code /**} static resolver. The
     * gateway owns only its own routes now - sign-in moved to the identity service - so the representative is
     * the operations summary, and the property is the ordering rather than the path.
     */
    @Test
    void aControllerRouteStillWinsOverTheStaticMapping() throws Exception {
        String answer = mvc.perform(get("/api/v1/ops/summary").session(signIn()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertFalse(answer.contains(SHELL_MARKER), "the shell answered for a controller route: " + answer);
    }

    @Test
    void anUnknownApiPathIsStillNotFoundAndNotAPage() throws Exception {
        MockHttpSession admin = signIn();

        String answer = mvc.perform(get("/api/v1/definitely-not-a-route").session(admin))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").isString())
                .andExpect(jsonPath("$.code").value("UNKNOWN_PATH"))
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertFalse(
                answer.contains(SHELL_MARKER),
                "the shell answered for an API path, which turns a client's 404 branch into a page of HTML");
        assertFalse(
                answer.contains("timestamp"),
                "the container's own error document is not the contract's two-field shape");
    }

    /**
     * The machine's endpoint lives under {@code /api/} too, but it is not a controller route: it is a WebSocket
     * handler mapping. A fallback that claimed it would hand an agent a document where it expects a handshake,
     * and the failure would look like a network problem on the machine's side.
     */
    @Test
    void theMachineEndpointIsNeverAnsweredWithAPage() throws Exception {
        MockHttpSession admin = signIn();
        var answer = mvc.perform(get("/api/v1/agent/session").session(admin)).andReturn();
        String type = String.valueOf(answer.getResponse().getContentType());

        assertFalse(
                answer.getResponse().getContentAsString().contains(SHELL_MARKER),
                "the agent's own endpoint answered a document, so the fallback shadows the handshake");
        assertFalse(type.contains("text/html"), "the machine's handshake path answered a page: " + type);
    }

    @Test
    void theShellExplainsItselfWhenNoBuildHasBeenDroppedIn() throws Exception {
        assertTrue(
                mvc.perform(get("/index.html"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString()
                        .contains("docs/API.md"),
                "an unbuilt control plane should tell the operator where the contract is, not show a blank"
                        + " window; the placeholder is the only thing that can say it");
    }

    private boolean shellAt(String path) throws Exception {
        return mvc.perform(get(path))
                .andReturn()
                .getResponse()
                .getContentAsString()
                .contains(SHELL_MARKER);
    }

    /** A signed-in operator built at the boundary; see {@link GatewayBoundaryAuth}. */
    private MockHttpSession signIn() {
        return GatewayBoundaryAuth.session(Role.OWNER);
    }
}
