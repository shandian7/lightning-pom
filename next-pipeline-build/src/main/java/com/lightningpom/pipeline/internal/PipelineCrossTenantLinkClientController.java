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

import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLinkStore;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The cross-tenant run links the identity service reads.
 *
 * <p>A link is the edge between a parent run in one tenant and a child run in another; both ends are named
 * because the authorization is a comparison between them.
 */
@RestController
@RequestMapping("/internal/pipeline-cross-tenant-link-client")
public class PipelineCrossTenantLinkClientController {

    private final PipelineCrossTenantRunLinkStore links;

    public PipelineCrossTenantLinkClientController(PipelineCrossTenantRunLinkStore links) {
        this.links = links;
    }

    /** The links a parent run owns. */
    @PostMapping("/links-by-parent")
    public List<LinkView> linksByParent(@RequestBody ParentRequest request) {
        UUID tenantId = InternalCaller.tenantId(request.tenantId());
        UUID runId = InternalCaller.id(request.runId(), "runId");
        return links.linksByParent(tenantId, runId).stream().map(LinkView::of).toList();
    }

    /** The link a child run belongs to, if any. */
    @PostMapping("/find-link-by-child")
    public LinkView findLinkByChild(@RequestBody ChildRequest request) {
        UUID tenantId = InternalCaller.tenantId(request.tenantId());
        UUID runId = InternalCaller.id(request.runId(), "runId");
        return links.findByChild(tenantId, runId).map(LinkView::of).orElse(null);
    }

    /** The read's request: the tenant and the run it names. */
    public record ParentRequest(String tenantId, String runId) {}

    /** The read's request: the tenant and the child run it names. */
    public record ChildRequest(String tenantId, String runId) {}

    /** One cross-tenant run link, as the reading service needs it. */
    public record LinkView(
            UUID parentTenantId,
            UUID parentRunId,
            UUID parentStageRunId,
            UUID parentDefinitionId,
            UUID childTenantId,
            UUID childRunId,
            UUID childDefinitionId,
            UUID grantId,
            String state) {

        static LinkView of(PipelineCrossTenantRunLink link) {
            return new LinkView(
                    link.parentTenantId(),
                    link.parentRunId(),
                    link.parentStageRunId(),
                    link.parentDefinitionId(),
                    link.childTenantId(),
                    link.childRunId(),
                    link.childDefinitionId(),
                    link.grantId(),
                    link.state().name());
        }
    }
}
