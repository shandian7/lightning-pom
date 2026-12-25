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
 * The one terminal frame of a transfer, for better or worse.
 *
 * <p>The design had a separate {@code FILE_FAIL}; it collapsed into this one, because a failure is a terminal
 * state and not a second kind of terminal state. Two messages meaning "this transfer is over" is how a peer
 * ends up waiting for the other one after receiving the first, and a code of {@link ErrorCode#OK} says
 * enough without a boolean agreeing as well.
 */
public record FileFinished(String transferId, ErrorCode code, String detail) implements TransferFrame {

    public FileFinished {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(transferId, "transferId");
        detail = detail == null ? "" : detail;
    }

    public static FileFinished succeeded(String transferId) {
        return new FileFinished(transferId, ErrorCode.OK, "");
    }

    public static FileFinished failed(String transferId, ErrorCode code, String detail) {
        return new FileFinished(transferId, Objects.requireNonNull(code, "code"), detail);
    }

    public boolean succeeded() {
        return code == ErrorCode.OK;
    }
}
