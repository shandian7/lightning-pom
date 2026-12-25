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
package com.lightningpom.core.agent;

/**
 * A machine tried to enroll with a public key that is already managed somewhere in this platform.
 *
 * <p>Identity here is the key, not the name and not the row id: {@code agent.public_key} carries a unique index
 * precisely so that "who is connecting" has one answer. Re-enrolling the same key under a new code would give it
 * two, and the second one would decide which row a handshake authenticates into.
 *
 * <p>The ordinary way to reach this is not an attack but an accident: a machine reinstalls, is given a fresh
 * code, and keeps the key pair in its data directory. The answer has to name what to do about it — revoke the
 * old agent first — rather than fail with whatever the database happened to say.
 */
public class AgentAlreadyEnrolledException extends RuntimeException {

    public AgentAlreadyEnrolledException(String message) {
        super(message);
    }
}
