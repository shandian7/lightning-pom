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
package com.lightningpom.core;

import java.util.Objects;
import java.util.UUID;

/**
 * Identity of an enrolled machine. Assigned by the control plane at enrollment, never chosen by
 * the agent.
 */
public record AgentId(UUID value) {

    public AgentId {
        Objects.requireNonNull(value, "value");
    }

    public static AgentId random() {
        return new AgentId(UUID.randomUUID());
    }

    /**
     * The text arrives from a caller's path or form field, so a failure says what was expected rather than
     * quoting {@code UUID}'s own message, which names neither the concept nor the caller's mistake — it reads
     * {@code Invalid UUID string: …}, and an operator staring at a 400 learns only that some string was bad.
     * The offending text is not echoed: this slot holds one id per request, and the bounded echo of
     * caller-supplied values belongs to the HTTP error advice, not to the domain type. The sentence itself is
     * written once in {@link Uuids}, beside the other ids a request carries.
     */
    public static AgentId parse(String text) {
        return new AgentId(Uuids.agent(text));
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
