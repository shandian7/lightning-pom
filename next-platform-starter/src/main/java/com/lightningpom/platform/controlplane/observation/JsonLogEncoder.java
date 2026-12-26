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

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.encoder.EncoderBase;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * One JSON object per log event, with no extra logging dependency (P1-9 structured logs).
 *
 * <p>A deployment that ships logs to a collector sets {@code LOGGING_CONFIG=classpath:logback-json-spring.xml}
 * and gets newline-delimited JSON containing the timestamp, level, service, thread, logger, message, stack
 * trace, and the fixed correlation fields from MDC. The default text layout stays unchanged so local
 * terminals and existing log assertions keep their readable pattern.
 *
 * <p>MDC keys are a fixed allowlist rather than every key present: the platform's own correlation fields
 * are known, and a request must not be able to mint unbounded JSON fields through a header or payload.
 * Values are bounded and escaped, so a newline or quote in a value cannot forge a second JSON line.
 */
public final class JsonLogEncoder extends EncoderBase<ILoggingEvent> {

    private static final List<String> MDC_FIELDS = List.of(
            "requestId",
            "traceId",
            "spanId",
            "tenantId",
            "runId",
            "stageRunId",
            "attempt",
            "instanceKey",
            "chainId",
            "grantId");
    private static final int MAX_MDC_CHARS = 128;

    @Override
    public byte[] headerBytes() {
        return new byte[0];
    }

    @Override
    public byte[] footerBytes() {
        return new byte[0];
    }

    @Override
    public byte[] encode(ILoggingEvent event) {
        StringBuilder json = new StringBuilder(256);
        json.append('{');
        field(json, "timestamp", Instant.ofEpochMilli(event.getTimeStamp()).toString());
        json.append(',');
        field(json, "level", event.getLevel().toString());
        json.append(',');
        field(json, "service", service());
        json.append(',');
        field(json, "thread", event.getThreadName());
        json.append(',');
        field(json, "logger", event.getLoggerName());
        json.append(',');
        field(json, "message", event.getFormattedMessage());
        Map<String, String> mdc = event.getMDCPropertyMap();
        if (mdc != null) {
            for (String key : MDC_FIELDS) {
                String value = mdc.get(key);
                if (value != null && !value.isEmpty()) {
                    json.append(',');
                    field(json, key, value.length() > MAX_MDC_CHARS ? value.substring(0, MAX_MDC_CHARS) : value);
                }
            }
        }
        IThrowableProxy throwable = event.getThrowableProxy();
        if (throwable != null) {
            json.append(',');
            field(json, "stack", ThrowableProxyUtil.asString(throwable));
        }
        json.append("}\n");
        return json.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void field(StringBuilder json, String name, String value) {
        json.append('"').append(name).append("\":\"");
        if (value != null) {
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                switch (c) {
                    case '"' -> json.append("\\\"");
                    case '\\' -> json.append("\\\\");
                    case '\n' -> json.append("\\n");
                    case '\r' -> json.append("\\r");
                    case '\t' -> json.append("\\t");
                    default -> {
                        if (c < 0x20) {
                            json.append(String.format("\\u%04x", (int) c));
                        } else {
                            json.append(c);
                        }
                    }
                }
            }
        }
        json.append('"');
    }

    private static String service() {
        String fromEnv = System.getenv("LIGHTNINGPOM_SERVICE");
        if (fromEnv != null && !fromEnv.isBlank()) {
            return fromEnv;
        }
        String fromProperty = System.getProperty("spring.application.name");
        return fromProperty != null && !fromProperty.isBlank() ? fromProperty : "lightningpom";
    }
}
