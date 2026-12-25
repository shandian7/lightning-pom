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
package com.lightningpom.agent.exec;

import java.util.Locale;

/**
 * The account the agent runs as.
 *
 * <p>An agent that runs as root turns every allowed command into root code execution, and the command channel
 * has no sandbox that would make that acceptable. The refusal lives here rather than in one caller so the
 * command face, the service face and anything else that creates a process share the same answer.
 */
public final class ExecUser {

    private ExecUser() {}

    /** Refuses to continue on a POSIX machine when this JVM runs as root. Windows has no equivalent here. */
    public static void requireNonRoot() {
        String os = System.getProperty("os.name", "");
        if (os.toLowerCase(Locale.ROOT).contains("windows")) {
            return;
        }
        if ("root".equals(System.getProperty("user.name"))) {
            throw new IllegalStateException(
                    "the agent runs as root; command execution and service launch refuse to start"
                            + " (run the agent as a non-root user)");
        }
    }
}
