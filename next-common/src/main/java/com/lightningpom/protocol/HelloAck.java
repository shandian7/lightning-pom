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

/**
 * Server reply to {@link Hello}. {@code credentialId} names the enrolled key the agent must keep
 * using; a re-binding of a different key requires a fresh enrollment code.
 */
public record HelloAck(
        ProtocolVersion agreedVersion, String sessionId, String credentialId, long heartbeatIntervalMillis) {
    public HelloAck {
        Objects.requireNonNull(agreedVersion, "agreedVersion");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(credentialId, "credentialId");
    }
}
