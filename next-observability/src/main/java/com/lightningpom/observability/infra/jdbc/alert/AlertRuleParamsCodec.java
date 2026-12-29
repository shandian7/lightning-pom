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
package com.lightningpom.observability.infra.jdbc.alert;

import com.lightningpom.observability.core.alert.AlertRuleParams;
import com.lightningpom.observability.core.alert.AlertRuleType;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The one column shape for rule parameters: a short, ordered list of integer fields. It is deliberately not
 * JSON - the evaluator reads the whole row, and a tiny strict codec cannot quietly accept a field the rule type
 * does not have.
 */
final class AlertRuleParamsCodec {

    private AlertRuleParamsCodec() {}

    static String encode(AlertRuleParams params) {
        return switch (params) {
            case AlertRuleParams.AgentStale stale -> "staleMinutes=" + stale.staleMinutes();
            case AlertRuleParams.TransferStalled stalled -> "stalledMinutes=" + stalled.stalledMinutes();
            case AlertRuleParams.TransferFailed failed -> "windowMinutes=" + failed.windowMinutes();
            case AlertRuleParams.BuildFailed failed ->
                "windowMinutes=" + failed.windowMinutes() + ";failures=" + failed.failures();
            case AlertRuleParams.ReleaseFailed failed -> "windowMinutes=" + failed.windowMinutes();
            case AlertRuleParams.AgentResource resource ->
                "cpuPercent=" + resource.cpuPercent() + ";memoryPercent=" + resource.memoryPercent() + ";diskPercent="
                        + resource.diskPercent() + ";load1=" + resource.load1();
            case AlertRuleParams.ServiceFailed _ -> "";
            case AlertRuleParams.ServiceUnhealthy _ -> "";
        };
    }

    static AlertRuleParams decode(AlertRuleType type, String text) {
        Map<String, Integer> values = parseValues(text);
        try {
            return switch (type) {
                case AGENT_STALE -> {
                    requireOnly(values, "staleMinutes");
                    yield new AlertRuleParams.AgentStale(require(values, "staleMinutes"));
                }
                case TRANSFER_STALLED -> {
                    requireOnly(values, "stalledMinutes");
                    yield new AlertRuleParams.TransferStalled(require(values, "stalledMinutes"));
                }
                case TRANSFER_FAILED -> {
                    requireOnly(values, "windowMinutes");
                    yield new AlertRuleParams.TransferFailed(require(values, "windowMinutes"));
                }
                case BUILD_FAILED -> {
                    requireOnly(values, "windowMinutes", "failures");
                    yield new AlertRuleParams.BuildFailed(
                            require(values, "windowMinutes"), require(values, "failures"));
                }
                case RELEASE_FAILED_OR_PARTIAL -> {
                    requireOnly(values, "windowMinutes");
                    yield new AlertRuleParams.ReleaseFailed(require(values, "windowMinutes"));
                }
                case AGENT_RESOURCE -> {
                    requireOnly(values, "cpuPercent", "memoryPercent", "diskPercent", "load1");
                    yield new AlertRuleParams.AgentResource(
                            require(values, "cpuPercent"),
                            require(values, "memoryPercent"),
                            require(values, "diskPercent"),
                            require(values, "load1"));
                }
                case SERVICE_FAILED -> {
                    requireOnly(values);
                    yield new AlertRuleParams.ServiceFailed();
                }
                case SERVICE_UNHEALTHY -> {
                    requireOnly(values);
                    yield new AlertRuleParams.ServiceUnhealthy();
                }
            };
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("stored rule parameters are outside their bounds", e);
        }
    }

    /** Reads the {@code key=value;...} column into insertion order; a malformed pair is refused. */
    private static Map<String, Integer> parseValues(String text) {
        Map<String, Integer> values = new LinkedHashMap<>();
        if (text == null || text.isBlank()) {
            return values;
        }
        for (String part : text.split(";")) {
            int split = part.indexOf('=');
            if (split <= 0) {
                throw new IllegalStateException("stored rule parameters are malformed");
            }
            try {
                values.put(part.substring(0, split), Integer.parseInt(part.substring(split + 1)));
            } catch (NumberFormatException e) {
                throw new IllegalStateException("stored rule parameters are malformed", e);
            }
        }
        return values;
    }

    private static void requireOnly(Map<String, Integer> values, String... keys) {
        if (values.size() != keys.length) {
            throw new IllegalStateException("stored rule parameters carry a field this rule type does not have");
        }
        for (String key : keys) {
            if (!values.containsKey(key)) {
                throw new IllegalStateException("stored rule parameters are missing " + key);
            }
        }
    }

    private static int require(Map<String, Integer> values, String key) {
        Integer value = values.get(key);
        if (value == null) {
            throw new IllegalStateException("stored rule parameters are missing " + key);
        }
        return value;
    }
}
