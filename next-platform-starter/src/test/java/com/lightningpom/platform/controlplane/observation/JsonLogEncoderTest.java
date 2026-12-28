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
package com.lightningpom.platform.controlplane.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class JsonLogEncoderTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void emitsOneEscapedJsonLineWithCorrelationFieldsAndStack() throws Exception {
        JsonLogEncoder encoder = new JsonLogEncoder();
        encoder.start();
        LoggingEvent event = event("quote \" backslash \\ newline\n control \001");
        event.setMDCPropertyMap(Map.of(
                "requestId", "req-1",
                "traceId", "4bf92f3577b34da6a3ce929d0e0e4736",
                "spanId", "00f067aa0ba902b7",
                "tenantId", "tenant-1",
                "unexpected", "must-not-appear"));
        event.setThrowableProxy(new ThrowableProxy(new IllegalStateException("boom")));

        byte[] bytes = encoder.encode(event);
        String line = new String(bytes, StandardCharsets.UTF_8);
        assertTrue(line.endsWith("\n"), "one JSON line per event");
        assertEquals(1, line.split("\n", -1).length - 1, "no embedded raw newline");

        JsonNode node = JSON.readTree(line);
        assertEquals("ERROR", node.get("level").asText());
        assertEquals(
                "quote \" backslash \\ newline\n control \001",
                node.get("message").asText());
        assertEquals("req-1", node.get("requestId").asText());
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", node.get("traceId").asText());
        assertEquals("00f067aa0ba902b7", node.get("spanId").asText());
        assertEquals("tenant-1", node.get("tenantId").asText());
        assertFalse(node.has("unexpected"), "MDC keys outside the allowlist must not be emitted");
        assertTrue(node.get("stack").asText().contains("IllegalStateException: boom"));
        assertTrue(node.get("timestamp").asText().endsWith("Z"));
    }

    @Test
    void boundsMdcValuesAndOmitsAbsentFields() throws Exception {
        JsonLogEncoder encoder = new JsonLogEncoder();
        encoder.start();
        LoggingEvent event = event("ok");
        event.setMDCPropertyMap(Map.of("requestId", "x".repeat(300)));

        JsonNode node = JSON.readTree(new String(encoder.encode(event), StandardCharsets.UTF_8));
        assertEquals(128, node.get("requestId").asText().length());
        assertFalse(node.has("traceId"));
        assertFalse(node.has("stack"));
    }

    private static LoggingEvent event(String message) {
        LoggerContext context = new LoggerContext();
        Logger logger = context.getLogger(JsonLogEncoderTest.class);
        LoggingEvent event = new LoggingEvent(
                "com.lightningpom.platform.controlplane.observation.JsonLogEncoderTest",
                logger,
                Level.ERROR,
                message,
                null,
                null);
        event.setTimeStamp(1_765_000_000_000L);
        event.setThreadName("test-thread");
        return event;
    }
}
