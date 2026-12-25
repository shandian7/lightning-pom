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
 * The predicates the engine evaluates. All of them are thresholds: the failure-shaped ones use a window of N=1,
 * so one state machine covers every rule; the resource one compares the latest agent sample.
 */
public enum AlertRuleType {
    AGENT_STALE,
    TRANSFER_STALLED,
    TRANSFER_FAILED,
    BUILD_FAILED,
    RELEASE_FAILED_OR_PARTIAL,
    AGENT_RESOURCE,
    SERVICE_FAILED,
    SERVICE_UNHEALTHY
}
