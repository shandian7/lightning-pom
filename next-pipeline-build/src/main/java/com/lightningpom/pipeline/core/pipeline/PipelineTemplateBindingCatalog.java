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

import com.lightningpom.core.TenantId;
import java.util.UUID;

/**
 * The one question instantiation asks about a recipient-supplied resource: does this tenant own a live
 * one of that kind? Keeping it a port means the sharing use case does not depend on five stores, and
 * the adapter is where "a revoked agent is not bindable" lives.
 */
@FunctionalInterface
public interface PipelineTemplateBindingCatalog {

    boolean exists(TenantId tenant, PipelineTemplatePortability.ResourceType resourceType, UUID resourceId);
}
