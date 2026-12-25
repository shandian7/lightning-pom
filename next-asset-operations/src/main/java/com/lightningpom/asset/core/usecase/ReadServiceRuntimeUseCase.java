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

import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.service.ServiceRuntime;
import com.lightningpom.core.service.ServiceRuntimeStore;
import java.util.UUID;

/**
 * The runtime mirror of one service, read in the caller's own tenant.
 *
 * <p>The mirror is a fact about a machine, so the read reuses {@link Action#READ_AGENTS}, the same action the
 * service's own definition read uses. A service that was never started has no mirror, and that is an ordinary
 * answer rather than a failure: the caller asked what the service is doing and the answer is "nothing yet".
 *
 * <p>The tenant is the caller's own and is derived here rather than read out of the definition row that
 * happens to sit next to it. A row's tenant is a fact about the row; the tenant a request may read in is a
 * fact about the caller, and the two are only the same value for as long as every read of that row agrees.
 * Deriving it in one place is what keeps a later edit from reading one row's tenant and passing it to another
 * read.
 */
public final class ReadServiceRuntimeUseCase {

    public static final Action ACTION = Action.READ_AGENTS;

    private final ServiceRuntimeStore runtimes;

    public ReadServiceRuntimeUseCase(ServiceRuntimeStore runtimes) {
        this.runtimes = runtimes;
    }

    /** The mirror row, or {@code null} when the service has never reported one. */
    public ServiceRuntime read(Principal caller, UUID serviceId) {
        RoleBasedAuthorizer.require(caller, ACTION, caller.tenant());
        return runtimes.find(caller.tenant(), serviceId).orElse(null);
    }
}
