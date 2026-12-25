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

import java.time.Instant;

/** Delivery state, claim and retry bookkeeping of one cross-tenant run link. */
public record CrossTenantLinkDelivery(
        PipelineCrossTenantRunLink.Mode mode,
        PipelineCrossTenantRunLink.State state,
        int attempts,
        Instant nextAttemptAt,
        String claimToken,
        Instant claimExpiresAt,
        String lastError,
        Instant appliedAt) {}
