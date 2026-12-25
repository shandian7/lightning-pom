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
 * "Give up on this transfer, and do not keep the bytes for a later attempt."
 *
 * <p>This is not the same statement as a failed {@link FileFinished}, and the difference is the whole reason
 * the frame exists. A link that drops leaves the partial exactly where it is, because the design
 * promises a later session can resume from it. A cancel promises the opposite: whoever owns this transfer
 * says it is not coming back, so the other side deletes what it holds instead of carrying a half file until
 * the expiry window happens to collect it.
 *
 * <p>Because it is a request rather than a terminal, the peer still answers with {@link FileFinished} — one
 * message meaning "this transfer is over", as before. The cancel just decides whether the partial survives
 * to see that answer.
 */
public record FileCancel(String transferId, String reason) implements TransferFrame {

    /** Long enough for a person's sentence, short enough that a frame cannot be padded out with a paste. */
    public static final int MAX_REASON_CHARS = 512;

    public FileCancel {
        Objects.requireNonNull(transferId, "transferId");
        if (!transferId.matches("[0-9a-fA-F-]{1,64}")) {
            throw new IllegalArgumentException("transferId must be hex digits and dashes, not '" + transferId + "'");
        }
        reason = reason == null ? "" : reason;
        for (int i = 0; i < reason.length(); i++) {
            if (Character.isISOControl(reason.charAt(i))) {
                throw new IllegalArgumentException("a cancel reason may not contain control characters");
            }
        }
        if (reason.length() > MAX_REASON_CHARS) {
            reason = reason.substring(0, MAX_REASON_CHARS);
        }
    }
}
