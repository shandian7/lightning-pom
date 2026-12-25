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
package com.lightningpom.identity.core.usecase;

import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.security.RoleDefinition;
import com.lightningpom.core.security.RoleStore;
import java.util.List;

/** Lists the caller tenant's role definitions; reading the roster needs READ_MEMBERSHIP. */
public final class ListRolesUseCase {

    private final RoleStore roles;

    public ListRolesUseCase(RoleStore roles) {
        this.roles = roles;
    }

    public List<RoleDefinition> list(Principal caller) {
        RoleBasedAuthorizer.require(caller, Action.READ_MEMBERSHIP, caller.tenant());
        return roles.list(caller.tenant());
    }
}
