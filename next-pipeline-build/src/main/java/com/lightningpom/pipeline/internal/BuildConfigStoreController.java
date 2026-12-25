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
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The build configurations the observability service reads.
 *
 * <p>An alert about a failing build only needs to name the configuration the build belongs to, so that is
 * the whole of what crosses the boundary. The rows themselves stay here: this service owns them.
 */
@RestController
@RequestMapping("/internal/build-config-store")
public class BuildConfigStoreController {

    private final BuildConfigStore configs;

    public BuildConfigStoreController(BuildConfigStore configs) {
        this.configs = configs;
    }

    /** The tenant's build configurations. */
    @PostMapping("/list")
    public List<BuildConfigView> list(@RequestBody ListRequest request) {
        TenantId tenant = InternalCaller.tenant(request.tenantId());
        return configs.list(tenant).stream().map(BuildConfigView::of).toList();
    }

    /** The read's request: the tenant the rows belong to. */
    public record ListRequest(String tenantId) {}

    /** One build configuration, as the reading service needs it: the id and nothing else. */
    public record BuildConfigView(UUID id) {

        static BuildConfigView of(BuildConfig config) {
            return new BuildConfigView(config.id());
        }
    }
}
