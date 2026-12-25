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
package com.lightningpom.core.port;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Who is signed in, where, and whether they still are.
 *
 * <p>Before this port the delivery had no answer to that question: a {@code Principal} was a snapshot taken at
 * login, and suspending an account or taking a role away only changed what the <em>next</em> login would build.
 * The registry is the row a session can be checked against, so those writes can end the sessions they affect.
 *
 * <p>The key is a digest of a random token kept in the session, never the container's session id: the id changes
 * on login and on every tenant switch, while the token does not. See {@code SessionTokens} for the minting half.
 *
 * <p><b>What this does not do.</b> This table is the authority on whether a session may still be used; the
 * session itself belongs to the servlet layer. The cluster delivery now shares that layer as well - its
 * {@code application-cluster.yml} selects Spring Session JDBC, backed by migration V45 - so a request that lands
 * on any instance finds the session and this row, and an eviction reaches whichever instance holds the session.
 * The standalone delivery keeps one container session and one row. The key is the token digest rather than the
 * servlet session id precisely because the id is rotated on login and on every tenant switch while the token is
 * not.
 */
public interface SessionRegistry {

    /** How recently a session must have been used to be shown as online. Matches the servlet idle timeout. */
    Duration ONLINE_WINDOW = Duration.ofMinutes(30);

    /** A request does not write {@code last_seen_at} more often than this; the read still happens every time. */
    Duration TOUCH_INTERVAL = Duration.ofSeconds(60);

    /**
     * Rows older than this are collected on the next successful login. Well above any session lifetime a
     * deployment is expected to configure, so the collector cannot remove a session that is still alive.
     */
    Duration STALE_AFTER = Duration.ofDays(7);

    void register(UUID id, UUID userId, TenantId tenant, String digest, Instant now);

    /**
     * Whether the digest still names a row. No time argument: a row is ended by logout or eviction, not by
     * going quiet - the container decides when an idle session dies, and the next request then arrives with no
     * authentication at all.
     */
    boolean isLive(String digest);

    /** Records activity, at most once per {@link #TOUCH_INTERVAL}. */
    void touch(String digest, Instant now);

    /** Follows a session into another tenant after {@code SelectTenantUseCase} moved it. */
    void move(String digest, TenantId tenant, Instant now);

    /** Ends one session by its token digest; used by logout. */
    void remove(String digest);

    /** Ends one session by its public id, bounded to the tenant the caller is standing in. */
    int removeInTenant(UUID sessionId, TenantId tenant);

    /** Ends every session an account holds, in every tenant. Used when the account is suspended. */
    int revokeAll(UUID userId);

    /**
     * Ends every session of an account except the one carrying {@code digest}. Used when a second factor is added
     * or removed: the browser that made the change keeps working, and the others must meet the new state at
     * their next request.
     */
    int revokeAllExcept(UUID userId, String digest);

    /** Ends the sessions an account holds in one tenant. Used when its roles change there. */
    int revokeInTenant(UUID userId, TenantId tenant);

    /**
     * Ends every session standing in one tenant, whoever holds it. Used when the tenant is suspended: the
     * registry row is the authority on whether a session may still be used, so removing the rows ends the
     * operators' work immediately instead of waiting for each request to be refused one by one. The container
     * session itself is left to its own idle timeout; the next authenticated request finds no live row.
     */
    int revokeTenant(TenantId tenant);

    /**
     * The sessions in one tenant that were used at or after {@code activeSince}, newest activity first.
     *
     * <p>{@code loginName} and {@code displayName} are part of the answer because the only caller renders them;
     * the adapter joins the account row rather than making the use case issue one query per session.
     */
    List<Session> listInTenant(TenantId tenant, Instant activeSince);

    /**
     * One page of the same online roster for a caller's row scope. SELF means the caller's own
     * sessions, so the owner column is {@code user_id}. The default slices {@link #listInTenant} for
     * the in-memory adapter; the JDBC adapter counts and pages in the database.
     */
    default PageResult<Session> pageInTenant(
            TenantId tenant, Instant activeSince, ResolvedScope scope, String callerId, PageRequest request) {
        List<Session> visible = listInTenant(tenant, activeSince).stream()
                .filter(session -> scope.allows(session.id(), session.userId().toString(), callerId))
                .toList();
        int from = (int) Math.min(request.offset(), visible.size());
        int to = Math.min(from + request.size(), visible.size());
        return PageResult.of(visible.subList(from, to), visible.size(), request);
    }

    /** Deletes rows whose last activity is older than {@code before}; called opportunistically on login. */
    int deleteStale(Instant before);

    record Session(UUID id, UUID userId, String loginName, String displayName, Instant createdAt, Instant lastSeenAt) {

        public Session {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(userId, "userId");
            Objects.requireNonNull(loginName, "loginName");
            Objects.requireNonNull(createdAt, "createdAt");
            Objects.requireNonNull(lastSeenAt, "lastSeenAt");
        }
    }
}
