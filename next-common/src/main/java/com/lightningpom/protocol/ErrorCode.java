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

/**
 * Stable error codes shared by control-plane, runner and agent. Codes are part of the wire
 * contract: never renumber, only append.
 */
public enum ErrorCode {
    OK(0),
    INVALID_REQUEST(1001),
    UNAUTHORIZED(1002),
    NOT_FOUND(1003),
    CONFLICT(1004),
    RATE_LIMITED(1005),
    UNSUPPORTED_PROTOCOL_VERSION(1006),
    NOT_SUPPORTED(1007),
    TIMEOUT(1008),
    /**
     * Somebody who owns the transfer told it to stop, and it will not come back. Distinct from a failure
     * because a failure leaves the partial for a resume and a cancellation deletes it.
     */
    CANCELLED(1009),
    /**
     * Larger than this deployment can carry — the file itself, or the frame a transfer of this size and
     * block size would have to answer with. Says the same thing to the person uploading as the servlet
     * container's own multipart ceiling does, so both arrive as one HTTP status.
     */
    TOO_LARGE(1010),
    /**
     * The file a request names is not on the machine. Separate from {@link #NOT_FOUND} because that code on
     * the file channel means "no such transfer", and separate from {@link #INVALID_REQUEST} because a path
     * the agent refuses is not the same answer as a path that is simply empty: a release rollback records
     * a file it did not overwrite, and it must not record one it could not inspect.
     */
    NO_SUCH_FILE(1011),
    INTERNAL(2001);

    private final int code;

    ErrorCode(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }
}
