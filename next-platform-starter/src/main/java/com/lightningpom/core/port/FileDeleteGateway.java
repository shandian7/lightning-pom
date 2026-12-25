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

import com.lightningpom.core.agent.AgentRecord;

/**
 * How the control plane takes one file back off a managed machine.
 *
 * <p>The counterpart of {@link FilePushGateway}: a release puts files on machines, and a rollback has to be
 * able to take the files it created off again. The path is named the same way the push names it - a root the
 * agent configured plus a relative path - so the agent resolves it against its own configuration and the
 * control plane never names a path on the machine itself.
 *
 * <p>Deleting is not a transfer, so there is no size and no digest: nothing moves, and the only question is
 * whether the file is gone.
 */
public interface FileDeleteGateway {

    /**
     * Removes one file from one machine.
     *
     * @throws AgentUnreachableException when the agent has no live session, or the link died mid-request
     * @throws FileTransferRejectedException when the agent refused, and the file is still there
     */
    void delete(AgentRecord agent, FileDelete delete);

    /**
     * One file, one root. The relative path is the same string a push would have used for that file.
     */
    record FileDelete(String rootId, String relativePath) {

        public FileDelete {
            if (rootId == null || rootId.isBlank()) {
                throw new IllegalArgumentException("a file delete needs a root id");
            }
            if (relativePath == null || relativePath.isBlank()) {
                throw new IllegalArgumentException("a file delete needs a relative path");
            }
            if (relativePath.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("a relative path must not contain NUL");
            }
        }
    }
}
