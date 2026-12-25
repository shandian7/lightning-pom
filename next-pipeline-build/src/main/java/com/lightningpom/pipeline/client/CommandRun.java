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
package com.lightningpom.pipeline.client;

import com.lightningpom.core.command.CommandRunStatus;
import java.util.UUID;

/**
 * The command-run facts the pipeline service reads.
 *
 * <p>The command-run rows belong to the asset-operations service. A pipeline stage that dispatched a
 * command needs to know whether that command finished, what it exited with and how much it wrote - and
 * nothing else. The output text itself stays on the command channel's side of the boundary; the digests and
 * the byte counts are the summary of it.
 */
public record CommandRun(
        UUID id,
        String commandId,
        CommandRunStatus status,
        String failureReason,
        Integer exitCode,
        int stdoutBytes,
        int stderrBytes) {}
