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
 * The engine was asked and did not answer.
 *
 * <p>Not an {@link ErrorFrame}: the control plane treats an ERROR arriving on the agent endpoint as a
 * protocol violation and closes the session, while a listing that failed is an ordinary outcome the
 * operator needs to read.
 *
 * <p>The reason is a small vocabulary code ({@code ENGINE_UNAVAILABLE}, {@code NOT_FOUND}, {@code UNAUTHORIZED},
 * {@code CONFLICT}, {@code REJECTED}, {@code MANIFEST_UNKNOWN}, {@code BUSY}), never the engine's own message and
 * never a sentence. {@code BUSY} answers a container log open or an exec open while this agent already serves one;
 * it is a capacity answer, not an engine failure, and the caller's next step is to close the session it has. The engine's
 * text can name {@code DOCKER_HOST}, which can carry credentials; the class that failed is the fact worth keeping,
 * and its name is logged on the agent side rather than sent.
 */
public record DockerFailure(String requestId, String reason) {

    public DockerFailure {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(reason, "reason");
    }
}
