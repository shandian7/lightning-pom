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
package com.lightningpom.asset.internal;

import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.script.ScriptNotFoundException;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.platform.controlplane.security.InternalCallers;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The script library, as another service reads it.
 *
 * <p>The rows live here, so this is the side that answers: the library is read, never written, over this
 * route. The tenant is an argument of the request rather than a property of the reader, so a caller that
 * forgot one cannot read another tenant's scripts, and an id from another tenant is a refusal rather than
 * an empty answer.
 */
@RestController
@RequestMapping("/internal/script-store")
public class ScriptStoreInternalController {

    private final ScriptStore scripts;

    public ScriptStoreInternalController(ScriptStore scripts) {
        this.scripts = scripts;
    }

    /** One script of the caller's tenant. */
    @PostMapping("/find")
    public InternalApi.ScriptSummary find(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.FindScriptRequest request) {
        Principal caller = InternalCallers.principal(headers);
        TenantId tenant = TenantId.parse(request.tenantId());
        UUID id = InternalCallers.uuid(request.id(), "id");
        return InternalCallers.authorized(caller, () -> {
            RoleBasedAuthorizer.require(caller, Action.READ_SCRIPTS, tenant);
            return scripts.find(tenant, id)
                    .map(script -> new InternalApi.ScriptSummary(script.id(), script.kind()))
                    .orElseThrow(() -> new ScriptNotFoundException("no script " + id + " in this tenant"));
        });
    }
}
