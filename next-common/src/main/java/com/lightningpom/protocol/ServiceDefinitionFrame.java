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

/** Frame 70: one definition upsert or delete. Delete carries no payload, only the identity/version. */
public record ServiceDefinitionFrame(
        String requestId, String serviceId, long version, boolean delete, ServiceDefinitionPayload definition) {

    private static final String UUID_SHAPE =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    public ServiceDefinitionFrame {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
        Objects.requireNonNull(serviceId, "serviceId");
        if (!serviceId.matches(UUID_SHAPE)) {
            throw new IllegalArgumentException("serviceId must be a UUID");
        }
        if (version < 1 || version > ServiceDefinitionPayload.MAX_VERSION) {
            throw new IllegalArgumentException("version must be positive");
        }
        if (delete) {
            if (definition != null) {
                throw new IllegalArgumentException("a delete frame carries no definition");
            }
        } else {
            if (definition == null) {
                throw new IllegalArgumentException("an upsert frame needs a definition");
            }
            if (!serviceId.equals(definition.serviceId()) || version != definition.version()) {
                throw new IllegalArgumentException("the outer identity must match the definition");
            }
        }
    }
}
