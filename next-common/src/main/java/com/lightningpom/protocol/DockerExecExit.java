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
 * Ends an exec session with the code the engine reported for the process.
 *
 * <p>The agent sends this after the process has ended, including when it ended because the control plane sent
 * {@link DockerExecCancel}. {@link #UNKNOWN_EXIT_CODE} is the code when the engine no longer reports one -
 * a cancelled attach is often gone before its exit status can be read - so the control plane can still close
 * the terminal and say the code is unknown rather than invent zero.
 */
public record DockerExecExit(String requestId, int exitCode) {

    /** The engine could not report a code after the process was stopped. */
    public static final int UNKNOWN_EXIT_CODE = -1;

    public DockerExecExit {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
    }
}
