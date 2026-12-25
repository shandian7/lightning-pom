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
package com.lightningpom.observability.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildReleaseBatch;
import java.util.List;
import java.util.UUID;

/**
 * The release batches the observability service reads.
 *
 * <p>They belong to the pipeline-build service; an alert about a failed or partial release reads them to
 * know which releases ended badly.
 */
public interface BuildReleaseStore {

    /** The batches of one build configuration, newest first, at most {@code limit} of them. */
    List<BuildReleaseBatch> recentForConfig(TenantId tenant, UUID configId, int limit);
}
