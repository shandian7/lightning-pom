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
package com.lightningpom.observability.core.alert;

/**
 * The typed parameters of one rule. Keeping six records rather than a bag of nullable columns is what makes a
 * misspelled key a compile error and a value outside the engine's window a refusal at the edge.
 */
public sealed interface AlertRuleParams
        permits AlertRuleParams.AgentStale,
                AlertRuleParams.TransferStalled,
                AlertRuleParams.TransferFailed,
                AlertRuleParams.BuildFailed,
                AlertRuleParams.ReleaseFailed,
                AlertRuleParams.AgentResource,
                AlertRuleParams.ServiceFailed,
                AlertRuleParams.ServiceUnhealthy {

    AlertRuleType type();

    int MIN_MINUTES = 1;
    int MAX_MINUTES = 1_440;

    record AgentStale(int staleMinutes) implements AlertRuleParams {
        public AgentStale {
            minutes("staleMinutes", staleMinutes);
        }

        @Override
        public AlertRuleType type() {
            return AlertRuleType.AGENT_STALE;
        }
    }

    record TransferStalled(int stalledMinutes) implements AlertRuleParams {
        public TransferStalled {
            minutes("stalledMinutes", stalledMinutes);
        }

        @Override
        public AlertRuleType type() {
            return AlertRuleType.TRANSFER_STALLED;
        }
    }

    record TransferFailed(int windowMinutes) implements AlertRuleParams {
        public TransferFailed {
            minutes("windowMinutes", windowMinutes);
        }

        @Override
        public AlertRuleType type() {
            return AlertRuleType.TRANSFER_FAILED;
        }
    }

    record BuildFailed(int windowMinutes, int failures) implements AlertRuleParams {
        public BuildFailed {
            minutes("windowMinutes", windowMinutes);
            if (failures < 1 || failures > 100) {
                throw new IllegalArgumentException("failures must be 1 to 100");
            }
        }

        @Override
        public AlertRuleType type() {
            return AlertRuleType.BUILD_FAILED;
        }
    }

    /**
     * The four ceilings of a host sample. Zero means "this dimension is not part of the rule"; at least one must
     * be positive, because a rule that watches nothing would only ever report FALSE.
     */
    record AgentResource(int cpuPercent, int memoryPercent, int diskPercent, int load1) implements AlertRuleParams {
        public AgentResource {
            if (cpuPercent < 0
                    || memoryPercent < 0
                    || diskPercent < 0
                    || load1 < 0
                    || cpuPercent > 100
                    || memoryPercent > 100
                    || diskPercent > 100
                    || load1 > 1000) {
                throw new IllegalArgumentException("resource thresholds are percentages 0..100 and load 0..1000");
            }
            if (cpuPercent == 0 && memoryPercent == 0 && diskPercent == 0 && load1 == 0) {
                throw new IllegalArgumentException("at least one resource threshold must be positive");
            }
        }

        @Override
        public AlertRuleType type() {
            return AlertRuleType.AGENT_RESOURCE;
        }
    }

    record ReleaseFailed(int windowMinutes) implements AlertRuleParams {
        public ReleaseFailed {
            minutes("windowMinutes", windowMinutes);
        }

        @Override
        public AlertRuleType type() {
            return AlertRuleType.RELEASE_FAILED_OR_PARTIAL;
        }
    }

    /**
     * A steady-state rule: the agent's last report is either FAILED or it is not. There is no window or
     * threshold to tune, so the column carries no fields at all.
     */
    record ServiceFailed() implements AlertRuleParams {
        @Override
        public AlertRuleType type() {
            return AlertRuleType.SERVICE_FAILED;
        }
    }

    /**
     * The probe's steady-state rule: the agent's last verdict is either {@code UNHEALTHY} or it is not.
     * A service with no probe never reaches {@code UNHEALTHY}, so one rule cannot fire on machines that did not
     * opt in.
     */
    record ServiceUnhealthy() implements AlertRuleParams {
        @Override
        public AlertRuleType type() {
            return AlertRuleType.SERVICE_UNHEALTHY;
        }
    }

    /** Shared by the nested rule records; non-private so nestmate calls stay visible to static analysis. */
    static void minutes(String field, int value) {
        if (value < MIN_MINUTES || value > MAX_MINUTES) {
            throw new IllegalArgumentException(field + " must be " + MIN_MINUTES + " to " + MAX_MINUTES);
        }
    }
}
