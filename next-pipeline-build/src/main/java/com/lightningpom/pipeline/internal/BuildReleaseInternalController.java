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
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Reading a configuration's recent release batches, for the service that alerts about failed ones.
 *
 * <p>The batch is the aggregate this service writes; the alert only needs to name a failure, so the whole record
 * crosses as it stands rather than being flattened into a second shape that could drift from it.
 */
@RestController
@RequestMapping("/internal/build-releases")
public class BuildReleaseInternalController {

    private final BuildReleaseStore releases;

    public BuildReleaseInternalController(BuildReleaseStore releases) {
        this.releases = releases;
    }

    @PostMapping("/recent-for-config")
    public List<BuildReleaseBatch> recentForConfig(@RequestBody ConfigRef request) {
        return releases.recentForConfig(
                TenantId.parse(request.tenant()), UUID.fromString(request.configId()), request.limit());
    }

    public record ConfigRef(String tenant, String configId, int limit) {}
}
