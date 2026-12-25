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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * A cluster control plane that can reach Nacos takes its configuration from there.
 *
 * <p>{@code ClusterAssemblyTest} proves the other half — that the shipped {@code optional:nacos:} import lets the
 * assembly boot when the server is unreachable. Nobody has ever put a live server behind that import, so "optional"
 * has only been observed in its degraded form and "lightningpom.yaml is read" has been an assumption.
 *
 * <p>Two things follow from measuring it. The target of the import is fixed while the environment is being prepared,
 * so the only levers are the placeholders the shipped configuration already exposes:
 * {@code LIGHTNINGPOM_NACOS_ADDR} and {@code LIGHTNINGPOM_NACOS_NAMESPACE}. A {@code @DynamicPropertySource} value does
 * not reach the loader — it silently keeps reading the namespace the placeholders resolved to. And the key asserted
 * below is written by this class and by nobody else, with a random value, so neither a stale file nor a leftover
 * from an earlier run can satisfy it.
 *
 * <p>The publish is restored afterwards: whatever {@code lightningpom.yaml} held before is put back, or deleted if it
 * did not exist, so pointing a build at a shared Nacos does not leave test residue behind.
 *
 * <p>Skip is visible: without {@code LIGHTNINGPOM_NACOS_ADDR} no context starts, and the cluster report shows this
 * class as skipped rather than passing silently.
 */
@ActiveProfiles("cluster")
@Tag("cluster-delivery")
@EnabledIfEnvironmentVariable(named = "LIGHTNINGPOM_NACOS_ADDR", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ClusterConfigOnNacosTest {

    private static final String DATA_ID = "lightningpom.yaml";
    private static final String GROUP = "DEFAULT_GROUP";
    private static final String KEY = "lightningpom.nacos.probe";

    private static final String ADDRESS = System.getenv("LIGHTNINGPOM_NACOS_ADDR");
    private static final String NAMESPACE = System.getenv("LIGHTNINGPOM_NACOS_NAMESPACE");
    private static final String PROBE_VALUE = "nacos-" + UUID.randomUUID();

    /** The document as the server held it before this run, or null when there was none. */
    private static String original;

    @DynamicPropertySource
    static void localDependencies(DynamicPropertyRegistry registry) {
        registry.add("lightningpom.security.bootstrap-admin-login", () -> "nacos_probe_admin");
        registry.add("lightningpom.security.bootstrap-admin-password", () -> "nacos-probe-secret");
        // This suite talks to a real Nacos; the cluster profile still requires the deployment to state its audit
        // anchoring decision out loud, so say it here.
        registry.add("lightningpom.audit.anchoring", () -> "explicitly-disabled");
        registry.add("lightningpom.internal.token", () -> "cluster-test-token");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:target/nacos-probe-" + UUID.randomUUID() + ".db");
        registry.add("spring.datasource.driver-class-name", () -> "org.sqlite.JDBC");
    }

    @Autowired
    private Environment environment;

    @BeforeAll
    static void publishProbeIntoTheNamespaceTheShippedImportReads() throws IOException, InterruptedException {
        assumeTrue(
                NAMESPACE != null && !NAMESPACE.isBlank(),
                "LIGHTNINGPOM_NACOS_NAMESPACE is not set: the import would read the public namespace, which is"
                        + " not this test's to write into");

        HttpResponse<String> existing = send(HttpRequest.newBuilder(configUri("?dataId=" + encode(DATA_ID)
                        + "&groupName=" + encode(GROUP) + "&namespaceId=" + encode(NAMESPACE)))
                .timeout(Duration.ofSeconds(20))
                .GET());
        // A namespace nobody has published into answers 404 with "Config not exist"; that is the empty case here,
        // not a failure to reach the server.
        original = existing.statusCode() == 200 ? contentOf(existing.body()) : null;
    }

    /**
     * The document this run publishes: whatever the namespace already held, plus this run's probe line.
     *
     * <p>The separator is guaranteed rather than assumed, and that is a measured correction. Against a real
     * Nacos whose existing {@code lightningpom.yaml} ended without a line separator, the plain concatenation
     * reached the client as one line — {@code t4b.probe: value-from-live-nacoslightningpom.nacos.probe: nacos-…} —
     * so the probe became part of somebody else's value, {@code lightningpom.nacos.probe} resolved to null, and
     * this class failed its own assertion for a reason that had nothing to do with what it tests. Pinning the
     * rule in {@code NacosProbeDocumentTest} keeps it visible in a build, where this class is skipped without a
     * server to talk to.
     */
    static String mergedInto(String existing) {
        if (existing == null || existing.isEmpty()) {
            return probeLine();
        }
        return existing + (existing.endsWith(System.lineSeparator()) ? "" : System.lineSeparator()) + probeLine();
    }

    @AfterAll
    static void putTheNamespaceBackAsItWas() {
        try {
            if (original == null) {
                send(HttpRequest.newBuilder(configUri("?dataId=" + encode(DATA_ID) + "&groupName=" + encode(GROUP)
                                + "&namespaceId=" + encode(NAMESPACE)))
                        .timeout(Duration.ofSeconds(20))
                        .DELETE());
            } else {
                publish(original);
            }
        } catch (IOException | InterruptedException left) {
            // A random probe key left in a developer's own namespace is worth noticing, so this is reported
            // rather than swallowed.
            System.err.println("lightningpom: could not restore lightningpom.yaml on " + ADDRESS + ": " + left);
        }
    }

    @Test
    void theLiveNacosSuppliesWhatTheShippedImportAsksFor() throws IOException, InterruptedException {
        // Publish only after this context has registered its listener. Earlier cluster contexts in the same JVM
        // may already have cached an empty document; publishing before startup can lose that change in the race.
        publish(mergedInto(original));
        Awaitility.await()
                .atMost(Duration.ofSeconds(10))
                .alias("the live Nacos config reaches the Spring environment")
                .until(() -> environment.getProperty(KEY) != null);
        assertNotNull(
                environment.getProperty(KEY),
                () -> "lightningpom.yaml was not read from the live Nacos at " + ADDRESS + " namespace " + NAMESPACE);
        assertEquals(PROBE_VALUE, environment.getProperty(KEY));
    }

    private static String probeLine() {
        return KEY + ": " + PROBE_VALUE + System.lineSeparator();
    }

    private static void publish(String content) throws IOException, InterruptedException {
        HttpResponse<String> response = send(HttpRequest.newBuilder(configUri(""))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("dataId=" + encode(DATA_ID)
                        + "&groupName=" + encode(GROUP)
                        + "&namespaceId=" + encode(NAMESPACE)
                        + "&content=" + encode(content)
                        + "&srcUser=lightningpom-test")));
        assertEquals(
                200,
                response.statusCode(),
                () -> "lightningpom.yaml could not be published to " + ADDRESS + ": " + response.body());
    }

    /** The {@code content} field of the admin API's answer, read without pulling a JSON library into the test. */
    private static String contentOf(String body) {
        int start = body.indexOf("\"content\":\"");
        assumeTrue(start >= 0, "the Nacos admin API answered without a content field: " + body);
        int from = start + "\"content\":\"".length();
        StringBuilder value = new StringBuilder();
        for (int i = from; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '"') {
                break;
            }
            if (c == '\\' && i + 1 < body.length()) {
                char escaped = body.charAt(++i);
                value.append(
                        switch (escaped) {
                            case 'n' -> '\n';
                            case 'r' -> '\r';
                            case 't' -> '\t';
                            default -> escaped;
                        });
                continue;
            }
            value.append(c);
        }
        return value.toString();
    }

    private static URI configUri(String query) {
        return URI.create("http://" + ADDRESS + "/nacos/v3/admin/cs/config" + query);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static HttpResponse<String> send(HttpRequest.Builder builder) throws IOException, InterruptedException {
        try (HttpClient client =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
            return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
