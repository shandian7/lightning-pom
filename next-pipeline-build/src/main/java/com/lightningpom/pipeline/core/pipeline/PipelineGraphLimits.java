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

import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import java.util.Set;

/** Package-private ceilings and vocabularies shared by the v2 graph validators. */
final class PipelineGraphLimits {

    static final int MAX_PARAMETERS = 50;
    static final int MAX_OUTPUTS = 50;
    static final Set<String> EDGE_TERMINAL_STATUSES = Set.of("SUCCESS", "FAILURE", "PARTIAL", "ANY_TERMINAL", "ALWAYS");
    static final Set<PipelineFailurePolicy> FAILURE_POLICIES = Set.of(
            PipelineFailurePolicy.STOP_PIPELINE, PipelineFailurePolicy.STOP_BRANCH, PipelineFailurePolicy.CONTINUE);

    private PipelineGraphLimits() {}
}
