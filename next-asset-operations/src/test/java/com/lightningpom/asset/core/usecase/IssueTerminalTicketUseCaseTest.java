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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.asset.AssetNotFoundException;
import com.lightningpom.asset.core.terminal.HostKeyUnpinnedException;
import com.lightningpom.asset.core.terminal.TerminalCapacity;
import com.lightningpom.asset.core.terminal.TerminalCapacityException;
import com.lightningpom.asset.core.terminal.TerminalTicket;
import com.lightningpom.asset.core.terminal.TerminalTicketIssued;
import com.lightningpom.asset.core.terminal.TerminalTicketStore;
import com.lightningpom.asset.core.terminal.TerminalToken;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.page.PageSlices;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.Role;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IssueTerminalTicketUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");
    private static final Duration TTL = Duration.ofSeconds(30);
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Principal OWNER = new Principal("u-owner", TENANT, Set.of(Role.OWNER));
    private static final Principal OBSERVER = new Principal("u-observer", TENANT, Set.of(Role.OBSERVER));

    private final List<Asset> assets = new ArrayList<>();
    private final RecordingTickets tickets = new RecordingTickets();
    private boolean room = true;
    private final TerminalCapacity capacity = (tenant, userId) -> room;
    private static final String SESSION_DIGEST = "session-digest-1";

    private final IssueTerminalTicketUseCase issue =
            new IssueTerminalTicketUseCase(new ListAssetStore(assets), tickets, capacity);

    @Test
    void anOwnerGetsATokenWhoseDigestIsWhatWasStored() {
        Asset asset = asset(true);
        assets.add(asset);

        TerminalTicketIssued issued = issue.issue(OWNER, asset.id(), TTL, SESSION_DIGEST, NOW);

        assertFalse(issued.ticket().isBlank());
        assertEquals(NOW.plus(TTL), issued.expiresAt());
        TerminalTicket stored = tickets.created.getFirst();
        assertEquals(TerminalToken.digest(issued.ticket()), stored.tokenDigest());
        assertFalse(stored.tokenDigest().equals(issued.ticket()), "the store must not keep the token itself");
        assertEquals(TENANT, stored.tenant());
        assertEquals("u-owner", stored.userId());
        assertEquals(asset.id(), stored.assetId());
    }

    @Test
    void anObserverMayNotOpenATerminal() {
        Asset asset = asset(true);
        assets.add(asset);

        AuthorizationException refusal = assertThrows(
                AuthorizationException.class, () -> issue.issue(OBSERVER, asset.id(), TTL, SESSION_DIGEST, NOW));
        assertTrue(refusal.getMessage().contains("OPEN_TERMINAL"), refusal.getMessage());
        assertTrue(tickets.created.isEmpty());
    }

    @Test
    void anUnpinnedAssetIsRefusedUntilSomeoneProbes() {
        Asset asset = asset(false);
        assets.add(asset);

        assertThrows(HostKeyUnpinnedException.class, () -> issue.issue(OWNER, asset.id(), TTL, SESSION_DIGEST, NOW));
        assertTrue(tickets.created.isEmpty());
    }

    @Test
    void aFullInstanceRefusesBeforeMinting() {
        Asset asset = asset(true);
        assets.add(asset);
        room = false;

        assertThrows(TerminalCapacityException.class, () -> issue.issue(OWNER, asset.id(), TTL, SESSION_DIGEST, NOW));
        assertTrue(tickets.created.isEmpty());
    }

    /**
     * A caller can pile up tickets without ever presenting one; the registry's slot count only sees open
     * shells. The store's live count is the other half, and it is checked before a digest is minted.
     */
    @Test
    void aPileOfUnopenedTicketsIsRefusedBeforeMinting() {
        Asset asset = asset(true);
        assets.add(asset);
        tickets.live = IssueTerminalTicketUseCase.MAX_OUTSTANDING_TICKETS;

        assertThrows(TerminalCapacityException.class, () -> issue.issue(OWNER, asset.id(), TTL, SESSION_DIGEST, NOW));
        assertTrue(tickets.created.isEmpty(), "a refused issue must not leave a live digest behind");
    }

    @Test
    void oneBelowTheTicketCapIsStillAllowed() {
        Asset asset = asset(true);
        assets.add(asset);
        tickets.live = IssueTerminalTicketUseCase.MAX_OUTSTANDING_TICKETS - 1;

        assertFalse(issue.issue(OWNER, asset.id(), TTL, SESSION_DIGEST, NOW)
                .ticket()
                .isBlank());
        assertEquals(1, tickets.created.size());
    }

    @Test
    void anotherTenantsAssetIsNotVisible() {
        Asset asset = asset(true);
        assets.add(asset);

        assertThrows(
                AssetNotFoundException.class,
                () -> issue.issue(
                        new Principal("u-other", new TenantId(UUID.randomUUID()), Set.of(Role.OWNER)),
                        asset.id(),
                        TTL,
                        SESSION_DIGEST,
                        NOW));
    }

    private static Asset asset(boolean pinned) {
        Instant at = Instant.parse("2026-11-09T10:00:00Z");
        return new Asset(
                UUID.randomUUID(),
                TENANT,
                "edge-1",
                "10.0.0.1",
                22,
                "ops",
                AssetAuthType.PASSWORD,
                new SealedSecret("sealed", 1),
                pinned ? "SHA-256:abc" : null,
                null,
                at,
                "tester",
                at,
                "tester");
    }

    private static final class ListAssetStore implements AssetStore {

        private final List<Asset> assets;

        private ListAssetStore(List<Asset> assets) {
            this.assets = assets;
        }

        @Override
        public PageResult<Asset> page(
                TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
            return PageSlices.of(list(tenant), asset -> scope.allows(asset.id(), null, callerId), request);
        }

        /** Not a port method: this is the double's own list, the one {@link #page} slices. */
        public List<Asset> list(TenantId tenant) {
            return assets.stream()
                    .filter(asset -> asset.tenant().equals(tenant))
                    .toList();
        }

        @Override
        public Optional<Asset> find(TenantId tenant, UUID id) {
            return assets.stream()
                    .filter(asset -> asset.tenant().equals(tenant) && asset.id().equals(id))
                    .findFirst();
        }

        @Override
        public void create(Asset asset) {
            assets.add(asset);
        }

        @Override
        public boolean update(Asset asset, Instant expectedUpdatedAt) {
            return true;
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return false;
        }
    }

    private static final class RecordingTickets implements TerminalTicketStore {

        private final List<TerminalTicket> created = new ArrayList<>();
        private long live;

        @Override
        public void create(TerminalTicket ticket) {
            created.add(ticket);
        }

        @Override
        public Optional<TerminalTicket> consume(String tokenDigest, Instant now) {
            return Optional.empty();
        }

        @Override
        public long liveCount(TenantId tenant, String userId, Instant now) {
            return live;
        }
    }
}
