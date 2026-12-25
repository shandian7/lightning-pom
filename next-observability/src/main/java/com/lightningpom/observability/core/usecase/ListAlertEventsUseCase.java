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
package com.lightningpom.observability.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.observability.core.alert.AlertEvent;
import com.lightningpom.observability.core.alert.AlertStateStore;
import java.util.UUID;

/** The transition log; {@code ruleId} narrows it to one rule. A read, so no audit row. */
public final class ListAlertEventsUseCase {

    public static final Action ACTION = Action.READ_ALERTS;

    private final AlertStateStore states;

    public ListAlertEventsUseCase(AlertStateStore states) {
        this.states = states;
    }

    public PageResult<AlertEvent> page(Principal caller, TenantId tenant, UUID ruleId, PageRequest request) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        return states.pageEvents(tenant, ruleId, request);
    }
}
