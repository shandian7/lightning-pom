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
import org.springframework.test.web.servlet.MvcResult;

/**
 * The management endpoints, asked against the assembled control plane rather than by reading the actuator's
 * defaults.
 *
 * <p>Three claims need a running context to be true. The probe has to answer a monitor that holds no session,
 * so {@code /actuator/health} is the one anonymous management route and it must return the endpoint's JSON - not
 * the console shell that the {@code /**} static fallback serves for unknown GET paths. Everything else under
 * {@code /actuator/} has to stay behind the session, including endpoints this deployment never exposes. And the
 * console's own routes have to keep reaching the shell after the actuator mapping joined the same servlet.
 *
 * <p>MockMvc is the harness here for the same reason {@code SpaShellTest} uses it: the questions are handler
 * mapping and authorization precedence, which both happen before any bytes leave the process. A real connector
 * is asked by {@code StaticDeliveryTest} for the headers it sets, which is a different layer.
 */
@AutoConfigureMockMvc
@Import(GatewayBoundaryAuth.TestAuth.class)
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=actuator_admin",
            "lightningpom.security.bootstrap-admin-password=actuator-secret-long",
            // The delivery may import a Nacos document that narrows the exposure; this test asserts the shipped
            // posture (health/metrics/prometheus exposed, env not), so it pins that surface itself.
            "management.endpoints.web.exposure.include=health,metrics,prometheus"
        })
class ActuatorEndpointTest {

    private static final String DATABASE = "target/actuator-endpoint-" + UUID.randomUUID() + ".db";

    /** The shell's mount point; a page carrying it is the fallback answer, never a management read. */
    private static final String SHELL_MARKER = "id=\"lightningpom-shell\"";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    @Test
    void theHealthProbeAnswersAnonymousWithTheEndpointsJsonAndNotTheShell() throws Exception {
        MvcResult answer = mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andReturn();
        String body = answer.getResponse().getContentAsString();
        String type = String.valueOf(answer.getResponse().getContentType());

        assertTrue(type.contains("json"), "the health endpoint answered with " + type);
        assertFalse(type.contains("html"), "the health endpoint answered as a page: " + type);
        assertFalse(
                body.contains(SHELL_MARKER),
                "the SPA fallback answered for /actuator/health - the static /** resolver is shadowing the actuator"
                        + " mapping: " + body);
        // A probe is anonymous, so it gets the status; the component details name internals and are for a
        // signed-in operator (management.endpoint.health.show-details in application.yml).
        assertFalse(body.contains("\"components\""), "the anonymous probe was given the health details: " + body);
    }

    @Test
    void theMetricsEndpointIsNotReachableWithoutASession() throws Exception {
        String body = mvc.perform(get("/actuator/metrics"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("NOT_SIGNED_IN"))
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertFalse(body.contains(SHELL_MARKER), "the shell answered where the chain should have refused: " + body);
    }

    @Test
    void aSignedInOperatorReadsTheRegistryAndTheHealthDetails() throws Exception {
        MockHttpSession admin = signIn();

        String metrics = mvc.perform(get("/actuator/metrics").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.names").isArray())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertTrue(
                metrics.contains("lightningpom.agent.sessions.active"),
                "the live-session gauge is not in the registry the endpoint lists: " + metrics);
        assertTrue(
                metrics.contains("lightningpom.command.dispatch"),
                "the command counter is not in the registry the endpoint lists: " + metrics);

        String health = mvc.perform(get("/actuator/health").session(admin))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertTrue(
                health.contains("\"components\""),
                "the configured health roles did not authorize the details for a signed-in OWNER: " + health);
    }

    @Test
    void thePrometheusScrapeIsAuthenticatedAndReadsTheSameRegistry() throws Exception {
        mvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("NOT_SIGNED_IN"));

        MockHttpSession admin = signIn();
        MvcResult answer = mvc.perform(get("/actuator/prometheus").session(admin))
                .andExpect(status().isOk())
                .andReturn();
        String body = answer.getResponse().getContentAsString();
        String type = String.valueOf(answer.getResponse().getContentType());

        assertTrue(type.contains("text/plain"), "the scrape answered with " + type);
        assertTrue(
                body.contains("lightningpom_agent_sessions_active"),
                "the live-session gauge is missing from the Prometheus exposition: " + body);
        assertFalse(body.contains(SHELL_MARKER), "the shell answered a scrape: " + body);
    }

    @Test
    void aManagementEndpointThisDeploymentDoesNotExposeIsNotFoundRatherThanAPage() throws Exception {
        MockHttpSession admin = signIn();

        String body = mvc.perform(get("/actuator/env").session(admin))
                .andExpect(status().isNotFound())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertFalse(
                body.contains(SHELL_MARKER), "an unexposed management path came back as the console shell: " + body);
    }

    @Test
    void aClientRouteStillGetsTheShellWhileTheManagementNamespaceDoesNot() throws Exception {
        String body = mvc.perform(get("/tenants/members"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertTrue(body.contains(SHELL_MARKER), "the client router lost its fallback to the shell: " + body);
    }

    /**
     * A signed-in operator without the sign-in route: the fixture writes the session the chain reads, which is
     * the part under test here - the management mappings and their authorization precedence.
     */
    private MockHttpSession signIn() {
        return GatewayBoundaryAuth.session(Role.OWNER);
    }
}
