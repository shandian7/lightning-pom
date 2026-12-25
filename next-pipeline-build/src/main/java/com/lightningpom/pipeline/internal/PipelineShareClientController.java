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

import com.lightningpom.core.pipeline.PipelineTemplateShare;
import com.lightningpom.core.pipeline.PipelineTemplateShareStore;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The template shares the identity service reads and files while redeeming a cross-tenant invite.
 *
 * <p>The rows live in the template owner's tenant; this service owns them and answers from its store, so
 * identity never reaches into the table directly.
 */
@RestController
@RequestMapping("/internal/pipeline-share-client")
public class PipelineShareClientController {

    private final PipelineTemplateShareStore shares;

    public PipelineShareClientController(PipelineTemplateShareStore shares) {
        this.shares = shares;
    }

    /** One share for the pair (owner tenant, template, grantee), or nothing when none exists. */
    @PostMapping("/find-by-pair")
    public PipelineTemplateShare findByPair(@RequestBody PairRequest request) {
        return shares.findByPair(
                        InternalCaller.tenantId(request.tenantId()),
                        InternalCaller.id(request.templateId(), "templateId"),
                        InternalCaller.tenantId(request.granteeTenantId()))
                .orElse(null);
    }

    /** How many non-revoked share rows the template already carries. */
    @PostMapping("/count-for-template")
    public CountView countForTemplate(@RequestBody TemplateRequest request) {
        int count = shares.countForTemplate(
                InternalCaller.tenantId(request.tenantId()), InternalCaller.id(request.templateId(), "templateId"));
        return new CountView(count);
    }

    /** Files one share row. */
    @PostMapping("/create")
    public PipelineTemplateShare create(@RequestBody PipelineTemplateShare share) {
        return shares.create(share);
    }

    public record PairRequest(String tenantId, String templateId, String granteeTenantId) {}

    public record TemplateRequest(String tenantId, String templateId) {}

    public record CountView(int count) {}
}
