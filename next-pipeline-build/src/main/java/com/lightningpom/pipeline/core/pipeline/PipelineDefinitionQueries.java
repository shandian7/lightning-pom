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

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Definition reads: the pipeline configuration rows and their paging counts.
 *
 * <p>One facet of {@link PipelineStore}. New code depends on the facet it uses instead of the aggregate
 * facade, so a read-only collaborator cannot accidentally write and a test can fake the three methods it
 * calls rather than all eighty-five.
 */
public interface PipelineDefinitionQueries {

    Optional<PipelineDefinition> findDefinition(UUID tenantId, UUID definitionId);

    Optional<PipelineDefinition> findDefinitionIncludingDeleted(UUID tenantId, UUID definitionId);

    Optional<PipelineDefinition> findDefinitionByName(UUID tenantId, String name);

    List<PipelineDefinition> definitions(
            UUID tenantId, String name, Boolean enabled, Integer formatVersion, int limit, long offset);

    int countDefinitions(UUID tenantId, String name, Boolean enabled, Integer formatVersion);
}
