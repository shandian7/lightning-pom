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
package com.lightningpom.asset.core.usecase;

import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.core.TenantId;
import java.util.UUID;

/** The shared guards behind the service definition writes. */
final class ServiceUseCaseSupport {

    private ServiceUseCaseSupport() {}

    /**
     * A service records a script id as provenance for the definition handed to the agent. It is not a fetch
     * key and the agent never resolves it, but an id naming a script in another tenant is still a bad row:
     * the operator sees a script they cannot open, and any future reader that does resolve the id would cross
     * a tenant boundary. Refuse it at write time, while the tenant and the id are both in hand.
     */
    static void requireScriptInTenant(ScriptStore scripts, TenantId tenant, UUID scriptId) {
        if (scriptId == null) {
            return;
        }
        if (scripts.find(tenant, scriptId).isEmpty()) {
            throw new IllegalArgumentException("no such script in this tenant: " + scriptId);
        }
    }
}
