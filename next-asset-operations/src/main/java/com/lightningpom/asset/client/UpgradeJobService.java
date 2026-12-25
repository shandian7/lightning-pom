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
package com.lightningpom.asset.client;

import com.lightningpom.core.security.Principal;
import com.lightningpom.core.system.UpgradeStage;
import java.util.UUID;

/**
 * The progress face of an upgrade: open a job for an attempt and move it through its stages.
 *
 * <p>The contract belongs to the system-config service, which owns the upgrade job ledger. This module folds
 * an agent's progress report into that ledger, so it keeps its own copy of the port rather than importing a
 * class it may not depend on.
 *
 * <p>Nothing here executes anything. The executor - the code that downloads, verifies, unpacks, swaps a
 * pointer and restarts - writes its stages through {@link #advance}, so the job is the one thing the UI
 * polls and the two ledgers stay the detail they always were.
 */
public interface UpgradeJobService {

    /**
     * Opens the agent job for an attempt that already exists in the ledger, using the attempt's own id as the
     * job's id - the one mapping that needs no extra column, because the ledger row and the job are the same
     * attempt.
     *
     * <p>A null caller is the observer folding a frame: the session that carried it was already authorized,
     * and inventing a principal here would only be a signature with no meaning.
     */
    void startAgentJob(
            Principal caller,
            String tenantId,
            String agentId,
            UUID jobId,
            String fromVersion,
            String toVersion,
            String packageName,
            String packageSha256);

    /**
     * Moves a job to a stage. The executor calls this; a stage that is not a real stage, or a percentage
     * outside 0..100, is a programming error rather than something to quietly clamp.
     */
    void advance(UUID jobId, UpgradeStage stage, int percent, String detail);
}
