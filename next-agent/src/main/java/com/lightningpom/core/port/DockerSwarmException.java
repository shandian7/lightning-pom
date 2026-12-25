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
package com.lightningpom.core.port;

/**
 * The engine was asked a Swarm question and could not answer it.
 *
 * <p>One type with two reasons, because the caller's next step differs: {@code UNAVAILABLE} means this
 * machine cannot answer Swarm questions at all - it is not a Swarm manager, it has not joined a swarm, or its
 * engine could not be reached - so the operator has to pick another machine, while {@code REJECTED} means the
 * engine understood the question and refused it. Collapsing them would leave the operator with a refusal that
 * does not say whether another machine would have answered.
 */
public class DockerSwarmException extends RuntimeException {

    public enum Reason {
        /**
         * This machine cannot answer Swarm questions: it is not a Swarm manager, it has not joined a swarm, or
         * the engine could not be reached.
         */
        UNAVAILABLE,
        /** The engine refused the question itself. */
        REJECTED
    }

    private final Reason reason;

    public DockerSwarmException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
