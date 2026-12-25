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
package com.lightningpom.core.identity;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The registry of tenants themselves, as distinct from who belongs to them ({@link UserStore}).
 *
 * <p>Split in two because the questions differ: membership is asked per person and per role, and a tenant is
 * asked about by id and has one name. Putting them in one port would mean a method that reads a tenant exists
 * next to four that write roles, and the arch rules cannot tell that apart.
 */
public interface TenantStore {

    /**
     * Registers a tenant. Fails when the id is already taken — a tenant is never re-created over an old one,
     * because its audit chain and its agents would still be pointing at the history that was there.
     */
    void create(TenantId tenant, String displayName, Instant at);

    Optional<String> displayNameOf(TenantId tenant);

    /** Platform metadata read; the default keeps the small test doubles compiling. */
    default List<TenantRecord> listAll() {
        return List.of();
    }

    /** A tenant with no row (the standalone bootstrap) is active by definition. */
    default TenantStatus statusOf(TenantId tenant) {
        return TenantStatus.ACTIVE;
    }

    /** Supervisory reads fail open on a transient store error; the caller decides how to report it. */
    default boolean isSuspendedSafely(TenantId tenant, Consumer<RuntimeException> onFailure) {
        try {
            return statusOf(tenant) == TenantStatus.SUSPENDED;
        } catch (TenantStatusUnavailableException unavailable) {
            onFailure.accept(unavailable);
            return false;
        }
    }

    default void setStatus(TenantId tenant, TenantStatus status) {
        throw new UnsupportedOperationException("this tenant store cannot change tenant status");
    }

    /**
     * The listing switch. The default keeps stores and test doubles that predate the column working; an
     * empty read means "not recorded", which every reader treats as {@code PUBLIC} - the historical answer.
     */
    default Optional<TenantVisibility> visibilityOf(TenantId tenant) {
        return Optional.empty();
    }

    /** Stores carry the column; anything predating it (or a small test double) simply has nowhere to put
     *  the value, and founding must not fail because of a listing preference. */
    default void setVisibility(TenantId tenant, TenantVisibility visibility) {
        // no-op: no storage for the listing switch here
    }
}
