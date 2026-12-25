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
package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunQueries;
import java.util.UUID;

/**
 * The run a rerun starts from.
 *
 * <p>A rerun needs two facts about the run it starts from: the definition snapshot that run was launched
 * with, and the format version of that snapshot. Both live on the row, so the row has to be read before the
 * rerun is asked for - and reading it is the store's business rather than the route's. This use case is where
 * that read happens, which is why the authorization travels with it: a caller who may not run pipelines cannot
 * borrow the rerun route to learn whether a run exists.
 *
 * <p>The action is {@link Action#RUN_PIPELINES}, the same judgement the rerun itself is refused on, so the
 * read asks for nothing the rerun would not ask for and refuses nothing it would allow. The tenant is the
 * caller's own: the run is the caller's, or it is not there.
 */
public final class ReadPipelineRerunSourceUseCase {

    public static final Action ACTION = Action.RUN_PIPELINES;

    private final PipelineRunQueries store;

    public ReadPipelineRerunSourceUseCase(PipelineRunQueries store) {
        this.store = store;
    }

    public PipelineRun read(Principal caller, UUID runId) {
        RoleBasedAuthorizer.require(caller, ACTION, caller.tenant());
        return store.findRun(caller.tenant().value(), runId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline run not found"));
    }
}
