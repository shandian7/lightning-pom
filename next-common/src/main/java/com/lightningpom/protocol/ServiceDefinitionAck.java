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
package com.lightningpom.protocol;

import java.util.Objects;

/** Frame 71: the agent accepted or refused one definition version. */
public record ServiceDefinitionAck(String requestId, String serviceId, long version, boolean accepted, String reason) {

    public ServiceDefinitionAck {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
        Objects.requireNonNull(serviceId, "serviceId");
        if (version < 1) {
            throw new IllegalArgumentException("version must be positive");
        }
        if (accepted && reason != null) {
            throw new IllegalArgumentException("an accepted definition carries no refusal reason");
        }
        if (!accepted) {
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("a refusal names a reason");
            }
            if (reason.isBlank()) {
                throw new IllegalArgumentException("a refusal names a reason");
            }
            WireText.requireWellFormed(reason, "reason");
        }
    }
}
