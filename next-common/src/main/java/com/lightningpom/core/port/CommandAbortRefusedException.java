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
 * An abort the platform cannot deliver, and why.
 *
 * <p>Carries the protocol {@link ErrorCode} for the same reason {@link FileTransferRejectedException} does: a
 * caller has to be able to tell "that machine cannot do this" from "this instance is not the one holding it"
 * without parsing prose. The second one is the documented limit of aborting commands while there is no command
 * ledger - the instruction has nowhere to be recorded for another instance to pick up.
 */
public final class CommandAbortRefusedException extends RuntimeException {

    private final ErrorCode code;

    public CommandAbortRefusedException(ErrorCode code, String reason) {
        super(reason);
        this.code = Objects.requireNonNull(code, "code");
    }

    public ErrorCode code() {
        return code;
    }
}
