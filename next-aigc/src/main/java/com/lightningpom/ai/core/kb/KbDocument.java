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
package com.lightningpom.ai.core.kb;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.UUID;

/** One SOP, manual or ticket in the tenant's knowledge base. */
public record KbDocument(
        TenantId tenant,
        UUID id,
        UUID datasetId,
        String title,
        KbSourceType sourceType,
        String sourceRef,
        int chunkCount,
        String createdBy,
        Instant createdAt,
        Instant updatedAt) {}
