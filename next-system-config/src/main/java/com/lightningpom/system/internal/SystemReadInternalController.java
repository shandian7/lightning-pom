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
package com.lightningpom.system.internal;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.system.ReleaseChannel;
import com.lightningpom.core.system.ReleaseInfo;
import com.lightningpom.core.system.UpgradeJobStore;
import com.lightningpom.core.variable.TenantVariableResolver;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * System-config's tenant variables, upgrade ledger and release channel, as the other services reach them.
 *
 * <p>The variable resolver returns plaintext to the owning service that merges values into a run; the job
 * ledger and the channel are read so a sibling can fold a machine's progress in without holding a second
 * copy. These are internal routes and the deployment must keep them off the public edge.
 */
@RestController
@RequestMapping("/internal")
public class SystemReadInternalController {

    private final TenantVariableResolver variables;
    private final UpgradeJobStore jobs;
    private final ReleaseChannel channel;

    public SystemReadInternalController(
            TenantVariableResolver variables, UpgradeJobStore jobs, ReleaseChannel channel) {
        this.variables = variables;
        this.jobs = jobs;
        this.channel = channel;
    }

    /** Every tenant variable with secrets already opened. */
    @PostMapping("/tenant-variable/resolve")
    public Map<String, String> resolveVariables(@RequestBody TenantRef request) {
        return variables.values(TenantId.parse(request.tenant()));
    }

    /** One upgrade job by id, or an empty body when it does not exist. */
    @PostMapping("/upgrade-job-store/find")
    public UpgradeJobStore.UpgradeJob findJob(@RequestBody FindJobRequest request) {
        return jobs.find(request.id());
    }

    /** One page of jobs for a target, narrowed to one tenant when one is named. */
    @PostMapping("/upgrade-job-store/list")
    public List<UpgradeJobStore.UpgradeJob> listJobs(@RequestBody ListJobsRequest request) {
        return jobs.list(request.target(), request.tenantId(), request.limit());
    }

    /** Records or replaces one job row. */
    @PostMapping("/upgrade-job-store/record")
    public void recordJob(@RequestBody UpgradeJobStore.UpgradeJob job) {
        jobs.record(job);
    }

    /** The newest release of one component, or an empty body when none is known. */
    @PostMapping("/release-channel/latest")
    public ReleaseInfo latestRelease(@RequestBody ChannelRequest request) {
        return channel.latest(request.component()).orElse(null);
    }

    /** One exact release of one component, or an empty body when the channel does not carry it. */
    @PostMapping("/release-channel/by-version")
    public ReleaseInfo releaseByVersion(@RequestBody ChannelRequest request) {
        return channel.byVersion(request.component(), request.version()).orElse(null);
    }

    public record TenantRef(String tenant) {}

    public record FindJobRequest(UUID id) {}

    public record ListJobsRequest(String target, String tenantId, int limit) {}

    public record ChannelRequest(String component, String version) {}
}
