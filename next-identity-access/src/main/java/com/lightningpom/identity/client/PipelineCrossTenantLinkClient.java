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

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The cross-tenant run links, as the pipeline-build service owns them.
 *
 * <p>A link is the edge between a parent run in one tenant and a child run in another; both ends are named
 * because the authorization is a comparison between them.
 */
public interface PipelineCrossTenantLinkClient {

    /** The links a parent run owns. */
    List<PipelineCrossTenantLinkSummary> linksByParent(UUID parentTenantId, UUID parentRunId);

    /** The link a child run belongs to, if any. */
    Optional<PipelineCrossTenantLinkSummary> findLinkByChild(UUID childTenantId, UUID childRunId);
}
