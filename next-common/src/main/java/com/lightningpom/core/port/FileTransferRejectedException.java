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

import com.lightningpom.protocol.ErrorCode;
import java.util.Objects;

/**
 * A transfer that will not complete, and why.
 *
 * <p>Carries the protocol {@link ErrorCode} rather than only a message so a caller can branch on the reason
 * across versions — the same argument that made {@code ErrorFrame} do it. The distinction that matters here
 * is between "this agent refuses by policy" and "the connection died": the first is a caller's problem to
 * fix, the second is a retry, and conflating them is how an operator ends up re-uploading a file the agent
 * was never going to accept.
 */
public final class FileTransferRejectedException extends RuntimeException {

    private final ErrorCode code;

    public FileTransferRejectedException(ErrorCode code, String reason) {
        super(reason);
        this.code = Objects.requireNonNull(code, "code");
    }

    public ErrorCode code() {
        return code;
    }
}
