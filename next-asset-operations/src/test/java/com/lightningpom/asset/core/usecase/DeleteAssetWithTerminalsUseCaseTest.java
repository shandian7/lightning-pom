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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.asset.core.asset.AssetNotFoundException;
import com.lightningpom.asset.core.terminal.TerminalTicket;
import com.lightningpom.asset.core.terminal.TerminalTicketStore;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.core.terminal.TerminalSessionCloser;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The delete and the terminals it closes are one act, and the order is the point.
 *
 * <p>The row goes first and the shells follow, because a refused delete must not tear down somebody else's
 * terminal and a deleted asset must not leave this instance holding a credential and a shell behind a screen
 * that no longer lists it.
 */
class DeleteAssetWithTerminalsUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Principal OWNER = new Principal("owner-1", TENANT, Set.of(Role.OWNER));
    private static final Principal NOBODY = new Principal("nobody-1", TENANT, Set.of());
    private static final Instant NOW = Instant.parse("2026-12-03T09:00:00Z");

    private final List<String> events = new ArrayList<>();
    private final Assets assets = new Assets(events);
    private final Terminals terminals = new Terminals(events);
    private final Tickets tickets = new Tickets(events);

    @Test
    void theRowGoesFirstAndTheShellsFollowIt() {
        UUID assetId = assets.seed(TENANT);
        DeleteAssetWithTerminalsUseCase useCase = useCase();

        useCase.delete(OWNER, assetId, NOW);

        assertEquals(
                List.of("delete", "tickets", "close"),
                events,
                "the tickets go with the row, before the shells are closed");
        assertEquals(TENANT, terminals.tenant, "the tenant is the caller's own, not one read out of a row");
        assertEquals(assetId, terminals.assetId);
        assertEquals(DeleteAssetWithTerminalsUseCase.CLOSE_REASON, terminals.reason);
    }

    @Test
    void aRefusedDeleteLeavesTheShellsAlone() {
        UUID assetId = assets.seed(TENANT);

        assertThrows(AuthorizationException.class, () -> useCase().delete(NOBODY, assetId, NOW));
        assertEquals(List.of(), events, "a caller who may not manage assets tears down nothing");
    }

    @Test
    void anAssetThatIsNotThereIsNotFoundAndTheShellsStayOpen() {
        assertThrows(AssetNotFoundException.class, () -> useCase().delete(OWNER, UUID.randomUUID(), NOW));
        assertNull(terminals.reason, "a delete that never happened closes nothing");
    }

    private DeleteAssetWithTerminalsUseCase useCase() {
        return new DeleteAssetWithTerminalsUseCase(
                new DeleteAssetUseCase(assets, new Audit(), NoTransactionUnitOfWork.INSTANCE), terminals, tickets);
    }

    private static final class Assets implements AssetStore {

        private final Map<UUID, Asset> rows = new LinkedHashMap<>();
        private final List<String> events;

        Assets(List<String> events) {
            this.events = events;
        }

        UUID seed(TenantId tenant) {
            UUID id = UUID.randomUUID();
            rows.put(
                    id,
                    new Asset(
                            id,
                            tenant,
                            "widget",
                            "10.0.0.1",
                            22,
                            "root",
                            AssetAuthType.PASSWORD,
                            new SealedSecret("sealed", 1),
                            null,
                            null,
                            NOW,
                            "owner-1",
                            NOW,
                            "owner-1"));
            return id;
        }

        @Override
        public PageResult<Asset> page(
                TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
            return PageResult.of(List.of(), 0, request);
        }

        @Override
        public Optional<Asset> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id))
                    .filter(asset -> asset.tenant().equals(tenant));
        }

        @Override
        public void create(Asset asset) {
            rows.put(asset.id(), asset);
        }

        @Override
        public boolean update(Asset asset, Instant expectedUpdatedAt) {
            return false;
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            events.add("delete");
            rows.remove(id);
            return true;
        }
    }

    private static final class Terminals implements TerminalSessionCloser {

        private final List<String> events;
        private TenantId tenant;
        private UUID assetId;
        private String reason;

        Terminals(List<String> events) {
            this.events = events;
        }

        @Override
        public void closeAll(TenantId tenant, UUID assetId, String reason) {
            this.tenant = tenant;
            this.assetId = assetId;
            this.reason = reason;
            events.add("close");
        }
    }

    private static final class Audit implements AuditRecorder {

        @Override
        public void append(AuditEvent event) {}

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }

    private static final class Tickets implements TerminalTicketStore {
        private final List<String> events;

        Tickets(List<String> events) {
            this.events = events;
        }

        @Override
        public void create(TerminalTicket ticket) {
            throw new UnsupportedOperationException();
        }

        @Override
        public java.util.Optional<TerminalTicket> consume(String tokenDigest, Instant now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void deleteForAsset(TenantId tenant, UUID assetId) {
            events.add("tickets");
        }
    }
}
