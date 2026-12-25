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
package com.lightningpom.ai.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.Principal;
import java.util.Map;

/**
 * The pipeline-build catalog, as the MCP tools expose it: the tenant's pipeline definitions.
 */
public interface McpPipelineCatalogClient {

    /** One page of the tenant's pipeline definitions. */
    Map<String, Object> listPipelines(Principal caller, TenantId tenant, PageRequest page);
}
