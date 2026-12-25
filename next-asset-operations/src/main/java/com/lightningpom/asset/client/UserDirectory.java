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
package com.lightningpom.asset.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Role;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Who these account ids are, for the views that say who wrote a row.
 *
 * <p>The contract belongs to the identity-access service, which owns the account table. This module renders
 * actor names into its own views, so it keeps its own copy of the port rather than importing a class it may
 * not depend on.
 *
 * <p>An id with no account row - a suspended account whose membership is gone, or a row written before the
 * account carried a display name - is simply absent from the answer. Absence is not a fact the view invents
 * a value for: the caller keeps the id, which stays the handle support and audit need.
 */
public interface UserDirectory {

    /** One id's readable name: the display name when one is set, else the login name, else {@code null}. */
    String nameOf(String userId);

    /**
     * The page form: one read for every id on the page. Keys are the ids exactly as the view carries them,
     * so a caller looks up {@code names.get(view.createdBy())} without re-parsing; an id that resolved to no
     * account, or that is not a uuid at all, is absent.
     */
    Map<String, String> namesOf(Collection<String> userIds);

    /** The roles one person holds in one tenant; the batch dispatcher rebuilds their authority from it. */
    Set<Role> rolesOf(UUID userId, TenantId tenant);
}
