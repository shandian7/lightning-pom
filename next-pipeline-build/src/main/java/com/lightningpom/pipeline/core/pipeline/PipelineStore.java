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

/**
 * The pipeline aggregate's persistence facade: the compatibility bean that wires every facet together.
 *
 * <p>The interface was split along its consumers (definition reads and writes, run reads and writes, stage
 * reads and writes, retries, artifacts, logs and notifications) so a use case declares the capability it
 * needs. This facade remains the single Spring bean and the implementation type, and exists for the places
 * that genuinely cross every aggregate (the TCK and the composition root). New code should take the narrow
 * facet, not this interface; {@code PipelineStoreFacadeInventoryTest} records the remaining direct users and
 * only lets that list shrink.
 */
public interface PipelineStore
        extends PipelineDefinitionStore,
                PipelineRunStore,
                PipelineStageStore,
                PipelineArtifactStore,
                PipelineLogStore,
                PipelineNotificationStore {}
