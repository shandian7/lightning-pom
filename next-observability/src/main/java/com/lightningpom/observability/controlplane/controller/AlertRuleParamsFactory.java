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
package com.lightningpom.observability.controlplane.controller;

import com.lightningpom.observability.core.alert.AlertRuleParams;
import com.lightningpom.observability.core.alert.AlertRuleType;
import java.util.Locale;

/** Turns the request's rule type and loose parameter map into the typed params record a rule stores. */
final class AlertRuleParamsFactory {

    private AlertRuleParamsFactory() {}

    static AlertRuleParams create(String typeText, AlertRuleController.ParamsBody params) {
        if (typeText == null || typeText.isBlank()) {
            throw new IllegalArgumentException("a rule type is required");
        }
        AlertRuleType type;
        try {
            type = AlertRuleType.valueOf(typeText.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException _) {
            throw new IllegalArgumentException("a rule type is not one this build knows");
        }
        if (params == null) {
            throw new IllegalArgumentException("a rule needs its parameters");
        }
        return paramsFor(type, params);
    }

    /** One factory per known rule type; each parameter's required check keeps its field name. */
    private static AlertRuleParams paramsFor(AlertRuleType type, AlertRuleController.ParamsBody params) {
        return switch (type) {
            case AGENT_STALE -> new AlertRuleParams.AgentStale(required(params.staleMinutes(), "staleMinutes"));
            case TRANSFER_STALLED ->
                new AlertRuleParams.TransferStalled(required(params.stalledMinutes(), "stalledMinutes"));
            case TRANSFER_FAILED ->
                new AlertRuleParams.TransferFailed(required(params.windowMinutes(), "windowMinutes"));
            case BUILD_FAILED ->
                new AlertRuleParams.BuildFailed(
                        required(params.windowMinutes(), "windowMinutes"), required(params.failures(), "failures"));
            case RELEASE_FAILED_OR_PARTIAL ->
                new AlertRuleParams.ReleaseFailed(required(params.windowMinutes(), "windowMinutes"));
            case AGENT_RESOURCE ->
                new AlertRuleParams.AgentResource(
                        required(params.cpuPercent(), "cpuPercent"),
                        required(params.memoryPercent(), "memoryPercent"),
                        required(params.diskPercent(), "diskPercent"),
                        required(params.load1(), "load1"));
            case SERVICE_FAILED -> new AlertRuleParams.ServiceFailed();
            case SERVICE_UNHEALTHY -> new AlertRuleParams.ServiceUnhealthy();
        };
    }

    private static int required(Integer value, String field) {
        if (value == null) {
            throw new IllegalArgumentException(field + " is required for this rule type");
        }
        return value;
    }
}
