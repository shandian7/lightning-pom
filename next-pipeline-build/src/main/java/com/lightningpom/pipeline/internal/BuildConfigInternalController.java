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
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.util.List;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Reading the tenant's build configurations from another service.
 *
 * <p>Only the ids cross: an alert about a failing build names the configuration it belongs to and nothing more,
 * so the whole of what this door answers is one id per row. The rows themselves - repository, hooks, secrets -
 * stay here.
 */
@RestController
@RequestMapping("/internal/build-configs")
public class BuildConfigInternalController {

    private final BuildConfigStore configs;

    public BuildConfigInternalController(BuildConfigStore configs) {
        this.configs = configs;
    }

    @PostMapping("/ids")
    public List<IdView> ids(@RequestBody TenantRef request) {
        return configs.list(TenantId.parse(request.tenant())).stream()
                .map(config -> new IdView(config.id().toString()))
                .toList();
    }

    public record TenantRef(String tenant) {}

    public record IdView(String id) {}
}
