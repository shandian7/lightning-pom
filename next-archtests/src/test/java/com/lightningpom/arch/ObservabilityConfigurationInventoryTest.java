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
package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * P1-9 observability configuration inventory.
 *
 * <p>Every control-plane service ships its own copy of the actuator and security configuration, so a
 * probe that works on one service can be missing on another without a shared code path noticing. This
 * guard checks the deployment facts an orchestrator depends on: liveness and readiness probes exist and
 * are reachable without a session cookie, so a process that cannot serve traffic is detected and replaced
 * rather than left accepting connections.
 */
class ObservabilityConfigurationInventoryTest {

    private static final List<String> SERVICES = List.of(
            "next-access-gateway",
            "next-identity-access",
            "next-asset-operations",
            "next-pipeline-build",
            "next-aigc",
            "next-observability",
            "next-system-config",
            "next-audit-service");

    @Test
    void everyServiceExposesAnonymousLivenessAndReadinessProbes() throws IOException {
        for (String service : SERVICES) {
            String yaml = read(service + "/src/main/resources/application.yml");
            assertTrue(
                    yaml.contains("probes:") && yaml.contains("enabled: true"),
                    service + ": health probes are not enabled in application.yml");
            assertTrue(
                    yaml.contains("management:\n  tracing:") || yaml.contains("\n  tracing:"),
                    service + ": Micrometer Tracing is not configured");
            assertTrue(yaml.contains("fields: requestId"), service + ": requestId baggage correlation is missing");

            String logback = read(service + "/src/main/resources/logback-spring.xml");
            assertTrue(
                    logback.contains("%X{traceId:-}") && logback.contains("%X{spanId:-}"),
                    service + ": traceId/spanId are not in the log pattern");

            String pom = read(service + "/pom.xml");
            assertTrue(
                    pom.contains("spring-boot-micrometer-tracing-opentelemetry")
                            && pom.contains("micrometer-tracing-bridge-otel")
                            && pom.contains("opentelemetry-exporter-otlp"),
                    service + ": OTel tracing dependencies are missing");

            String security = securityConfiguration(service);
            assertTrue(
                    security.contains("\"/actuator/health/liveness\"")
                            && security.contains("\"/actuator/health/readiness\""),
                    service + ": liveness/readiness probes are not in the anonymous permitAll matcher");
        }
    }

    @Test
    void prometheusAlertRulesCoverTheCoreSloSignals() throws IOException {
        String alerts = read("docs/observability/prometheus-alerts.yml");
        for (String signal : List.of(
                "lightningpom_internal_calls_total",
                "lightningpom_internal_rate_limited_total",
                "pipeline_chain_dispatch_latency_seconds_bucket",
                "hikaricp_connections_acquire_seconds_sum",
                "lightningpom_sse_streams_total",
                "lightningpom_scheduler_failures_total",
                "lightningpom_audit_gaps")) {
            assertTrue(alerts.contains(signal), "the alert rules do not cover " + signal);
        }
        String metrics = read(
                "next-platform-starter/src/main/java/com/lightningpom/platform/controlplane/observation/ControlPlaneMetrics.java");
        assertTrue(metrics.contains("lightningpom.internal.calls"), "the internal-call SLO meter is missing");
        assertTrue(
                metrics.contains("lightningpom.internal.rate_limited"),
                "the internal-door rate-limit meter is missing");
        assertTrue(metrics.contains("lightningpom.sse.streams"), "the SSE interruption SLO meter is missing");
    }

    @Test
    void structuredJsonLoggingIsAvailableOnTheSharedClasspath() throws IOException {
        String shared = read("next-platform-starter/src/main/resources/logback-json-spring.xml");
        assertTrue(shared.contains("JsonLogEncoder"), "the JSON logback config must use JsonLogEncoder");
        assertTrue(shared.contains("RollingFileAppender"), "the JSON logback config must keep the rolling file");
        String encoder = read(
                "next-platform-starter/src/main/java/com/lightningpom/platform/controlplane/observation/JsonLogEncoder.java");
        assertTrue(encoder.contains("MDC_FIELDS"), "the JSON encoder must keep its MDC allowlist");
    }

    private static String securityConfiguration(String service) throws IOException {
        Path dir = root().resolve(service).resolve("src/main/java");
        try (var stream = Files.walk(dir)) {
            List<String> matches = stream.filter(path -> path.toString().endsWith("SecurityConfiguration.java")
                            || path.toString().endsWith("IdentityAccessConfiguration.java"))
                    .map(path -> {
                        try {
                            return Files.readString(path, StandardCharsets.UTF_8);
                        } catch (IOException e) {
                            throw new IllegalStateException(e);
                        }
                    })
                    .filter(text -> text.contains("/actuator/health"))
                    .toList();
            assertTrue(
                    matches.size() == 1,
                    service + ": expected one health security configuration, got " + matches.size());
            return matches.get(0);
        }
    }

    private static Path root() {
        Path here = Path.of(System.getProperty("user.dir"));
        return Files.isDirectory(here.resolve("next-common")) ? here : here.getParent();
    }

    private static String read(String relative) throws IOException {
        Path root = root();
        assertTrue(root != null && Files.isDirectory(root), "cannot locate the repository root from " + root);
        return Files.readString(root.resolve(relative), StandardCharsets.UTF_8);
    }
}
