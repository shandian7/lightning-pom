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
 * A Docker request the control plane cannot answer.
 *
 * <p>One type with three reasons, because the HTTP answer differs but the caller's shape does not: a
 * missing capability is the operator's mistake or an old agent, a failed request is the machine's engine
 * being unavailable, and a timeout is the machine not answering in time. A handler maps the reason to a
 * status; a caller that reads only the message would treat all three as "the platform broke".
 */
public class DockerRejectedException extends RuntimeException {

    public enum Reason {
        /** The agent never advertised the docker capability, so no request was sent. */
        NOT_SUPPORTED,
        /** The agent answered that its engine did not answer, or the answer could not be used. */
        FAILED,
        /** The agent did not answer the request at all before the deadline. */
        TIMED_OUT,
        /**
         * The machine's session ended while the request was in flight. Not a timeout: nothing is going to answer
         * later, and reporting fifteen minutes of "still working" for a machine that disconnected is the answer
         * that makes an operator distrust the screen.
         */
        SESSION_GONE,
        /**
         * The engine answered that this machine cannot answer Swarm questions: it is not a Swarm manager, it
         * has not joined a swarm, or the engine could not be reached. The operator's next step is to pick the
         * manager, not to retry - which is why it is its own reason and not a generic failure.
         */
        SWARM_UNAVAILABLE,
        /** The engine understood the Swarm question and refused it. */
        SWARM_REJECTED
    }

    private final Reason reason;

    public DockerRejectedException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
