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

/**
 * The vector side of the knowledge base. Ingestion and every vector query go through this port, so the storage
 * adapter never has to know whether the deployment uses a hosted model or the offline hashing fallback.
 *
 * <p>The dimension is part of the contract: PostgreSQL stores {@code vector(256)} and the JSON dialects store the
 * same fixed-length array. An implementation that cannot honour {@link #dimensions()} must refuse the call rather
 * than write a vector the schema cannot rank.
 */
public interface KbEmbedder {

    int dimensions();

    /** Embeds one chunk or query for the tenant whose configuration decides the endpoint and the model. */
    float[] embed(TenantId tenant, String text);
}
