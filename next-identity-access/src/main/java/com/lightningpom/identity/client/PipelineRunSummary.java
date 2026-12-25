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
package com.lightningpom.identity.client;

import java.util.UUID;

/**
 * One pipeline run, as the pipeline-build service reports it.
 *
 * <p>The three fields are the ones a cross-tenant authorization reads: which run it is, which tenant owns
 * it, and which definition it ran.
 */
public record PipelineRunSummary(UUID id, UUID tenantId, UUID definitionId) {}
