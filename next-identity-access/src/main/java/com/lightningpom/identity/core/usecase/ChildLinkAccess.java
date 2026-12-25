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
package com.lightningpom.identity.core.usecase;

import com.lightningpom.identity.client.PipelineCrossTenantLinkSummary;
import java.util.UUID;

/**
 * One cross-tenant child link, as a reader of a pipeline run is allowed to see it.
 *
 * <p>A readable link names the child tenant, the child run and the child definition; an unreadable one
 * names none of them and only says that the link exists and where it stands. The state is the link's own,
 * because "the child is still queued" is a fact about the link and not about the reader's permissions.
 */
record ChildLinkAccess(
        UUID parentStageRunId,
        UUID childTenantId,
        UUID childRunId,
        UUID childDefinitionId,
        boolean readable,
        PipelineCrossTenantLinkSummary.LinkState linkState) {}
