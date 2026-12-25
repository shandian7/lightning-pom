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
package com.lightningpom.agent.file;

import com.lightningpom.protocol.FileOpen;
import com.lightningpom.session.transfer.PartialTransfer;
import java.io.IOException;

/**
 * One transfer in flight. The ack prefix comes from the spool itself, so "what have I got" has one
 * answer rather than a cursor that could drift from the bytes on disk.
 */
record ActivePush(PartialTransfer partial, FileOpen open) {

    static void closeQuietly(ActivePush transfer) {
        if (transfer == null) {
            return;
        }
        try {
            transfer.partial().close();
        } catch (IOException bestEffortFailure) {
            // Already the least important problem of a session that has ended.
            System.getLogger(ActivePush.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }
}
