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
package com.lightningpom.pipeline.controlplane.controller;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.usecase.ListBuildReleasesUseCase;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * One configuration's releases across its runs.
 *
 * <p>This is the console's rollback picker: the previous successful batch may belong to a run that has
 * already left the recent-runs window, so a history assembled from the run list alone would silently lose
 * exactly the row the operator needs. The read is the build domain's, and its shape is the same
 * {@link ReleaseView} the per-run history answers, so the console has one type.
 */
@RestController
@RequestMapping("/api/v1/build-configs/{configId}/releases")
public class BuildReleaseController {

    private final ListBuildReleasesUseCase listReleases;

    public BuildReleaseController(ListBuildReleasesUseCase listReleases) {
        this.listReleases = listReleases;
    }

    @GetMapping
    public PageResult<ReleaseView> releases(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String configId,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return listReleases
                .pageForConfig(caller, caller.tenant(), Uuids.repository(configId), PageRequest.of(current, size))
                .map(ReleaseView::of);
    }
}
