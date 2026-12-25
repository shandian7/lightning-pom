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
package com.lightningpom.pipeline.internal;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.ReleaseBatchCounts;
import com.lightningpom.core.build.ReleaseBatchIdentity;
import com.lightningpom.core.build.ReleaseBatchOutcome;
import com.lightningpom.core.build.ReleaseBatchRequest;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The release batches the observability service reads.
 *
 * <p>An alert about a failed or partial release reads them to know which releases ended badly, so the
 * aggregate is what crosses the boundary: the per-target rows stay here, where the release lives.
 */
@RestController
@RequestMapping("/internal/build-release-store")
public class BuildReleaseStoreController {

    /** The window a caller that named no size gets. */
    private static final int DEFAULT_LIMIT = 20;

    private final BuildReleaseStore releases;

    public BuildReleaseStoreController(BuildReleaseStore releases) {
        this.releases = releases;
    }

    /** The batches of one build configuration, newest first. */
    @PostMapping("/recent-for-config")
    public List<ReleaseBatchView> recentForConfig(@RequestBody RecentRequest request) {
        TenantId tenant = InternalCaller.tenant(request.tenantId());
        UUID configId = InternalCaller.id(request.configId(), "configId");
        return releases.recentForConfig(tenant, configId, bounded(request.limit())).stream()
                .map(ReleaseBatchView::of)
                .toList();
    }

    /**
     * The window the caller asked for. Zero (or less) means the caller named no size and gets the default;
     * a size past the ceiling is refused rather than capped, because a capped answer to "give me 5000" is
     * the same lie as an unbounded one.
     */
    private static int bounded(Integer limit) {
        if (limit == null || limit <= 0) {
            return DEFAULT_LIMIT;
        }
        if (limit > PageRequest.MAX_SIZE) {
            throw new IllegalArgumentException(
                    "limit must be between 1 and " + PageRequest.MAX_SIZE + ", got " + limit);
        }
        return limit;
    }

    /** The read's request: the tenant, the configuration and the window. */
    public record RecentRequest(String tenantId, String configId, Integer limit) {}

    /**
     * One release batch, as the reading service needs it.
     *
     * <p>The four groups are the batch's own shape, so the reading service deserializes the aggregate
     * without a second copy of it: identity, counts, request and outcome.
     */
    public record ReleaseBatchView(
            ReleaseBatchIdentity identity,
            ReleaseBatchCounts counts,
            ReleaseBatchRequest request,
            ReleaseBatchOutcome outcome) {

        static ReleaseBatchView of(BuildReleaseBatch batch) {
            return new ReleaseBatchView(batch.identity(), batch.counts(), batch.request(), batch.outcome());
        }
    }
}
