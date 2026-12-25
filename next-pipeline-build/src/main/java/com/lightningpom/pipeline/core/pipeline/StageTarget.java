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
package com.lightningpom.pipeline.core.pipeline;

import java.util.UUID;

/** The execution target and the artifacts/replies this stage row points at. */
public record StageTarget(
        PipelineTargetKind targetKind,
        UUID targetId,
        UUID upstreamStageRunId,
        UUID buildRunId,
        UUID releaseBatchId,
        UUID scriptRunId,
        UUID commandRunId,
        UUID notificationDeliveryId,
        UUID runnerId) {}
