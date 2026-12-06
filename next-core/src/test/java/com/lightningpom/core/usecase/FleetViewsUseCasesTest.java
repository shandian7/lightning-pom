package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.AgentUpgradeRecord;
import com.lightningpom.core.agent.AgentUpgradeStatus;
import com.lightningpom.core.agent.AgentUpgradeStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.identity.TenantRecord;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.TenantVisibility;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The platform administrator's fleet views (M15-10): the picker and the ledger history across tenants. */
class FleetViewsUseCasesTest {

    private final Instant now = Instant.parse("2026-11-19T00:00:00Z");
    private final TenantId other = new TenantId(UUID.randomUUID());
    private final Principal admin = new Principal(UUID.randomUUID().toString(), TenantId.STANDALONE, Set.of());
    private final Principal owner =
            new Principal(UUID.randomUUID().toString(), TenantId.STANDALONE, Set.of(Role.OWNER));
    private final AgentRecord home = new AgentRecord(
            new AgentId(UUID.randomUUID()),
            TenantId.STANDALONE,
            "edge-1",
            "aa",
            "1.0.0",
            now,
            now,
            null,
            SubjectKind.AGENT);
    private final AgentRecord away = new AgentRecord(
            new AgentId(UUID.randomUUID()), other, "edge-2", "bb", "1.0.0", now, now, null, SubjectKind.AGENT);
    private final InMemoryAgents agents = new InMemoryAgents(home, away);
    private final InMemoryUpgrades upgrades = new InMemoryUpgrades();
    private final FixedTenants tenants = new FixedTenants(other);
    private final FixedAdmins admins = new FixedAdmins(UUID.fromString(admin.id()));

    @Test
    void thePickerSpansTenantsAndSortsByName() {
        List<AgentRecord> fleet = new ListFleetAgentsUseCase(agents, tenants, admins).fleet(admin, 200);

        assertEquals(
                List.of("edge-1", "edge-2"),
                fleet.stream().map(AgentRecord::name).toList());
    }

    @Test
    void thePickerRefusesACallerWhoIsNotAPlatformAdministrator() {
        assertThrows(
                AuthorizationException.class,
                () -> new ListFleetAgentsUseCase(agents, tenants, new FixedAdmins()).fleet(owner, 200));
    }

    @Test
    void theLedgerHistoryMergesEveryTenantsRowsNewestFirst() {
        upgrades.create(row(other, "u-1", now.minusSeconds(60)));
        upgrades.create(row(TenantId.STANDALONE, "u-2", now));

        List<AgentUpgradeRecord> rows = new ListAgentUpgradesUseCase(upgrades, tenants, admins).fleet(admin, 50);

        assertEquals(
                List.of("u-2", "u-1"), rows.stream().map(AgentUpgradeRecord::id).toList());
    }

    @Test
    void theLedgerHistoryRefusesACallerWhoIsNotAPlatformAdministrator() {
        assertThrows(
                AuthorizationException.class,
                () -> new ListAgentUpgradesUseCase(upgrades, tenants, new FixedAdmins()).fleet(owner, 50));
    }

    private AgentUpgradeRecord row(TenantId tenant, String id, Instant createdAt) {
        return row(tenant, id, createdAt, new AgentId(UUID.randomUUID()));
    }

    private AgentUpgradeRecord row(TenantId tenant, String id, Instant createdAt, AgentId agent) {
        return new AgentUpgradeRecord(
                tenant,
                id,
                agent,
                "agent-9.9.9.tar.gz",
                "1.0.0",
                "9.9.9",
                "a".repeat(64),
                AgentUpgradeStatus.PRECHECKED,
                "",
                null,
                null,
                admin.id(),
                createdAt,
                createdAt);
    }

    /**
     * T311: the ledger history could not be narrowed to one machine, so an attempt could not be followed
     * across tenants by the machine it was for.
     */
    @Test
    void theLedgerHistoryCanBeNarrowedToOneMachine() {
        AgentId target = new AgentId(UUID.randomUUID());
        upgrades.create(row(TenantId.STANDALONE, "u-mine", now, target));
        upgrades.create(row(other, "u-yours", now, new AgentId(UUID.randomUUID())));

        List<AgentUpgradeRecord> rows =
                new ListAgentUpgradesUseCase(upgrades, tenants, admins).fleet(admin, 50, target);

        assertEquals(
                List.of("u-mine"),
                rows.stream().map(AgentUpgradeRecord::id).toList(),
                "only the machine's own attempts");
    }

    /** T311: the fleet picker answered with the first few hundred machines and no way to ask for the rest. */
    @Test
    void thePickerIsAPageOverTheWholeFleet() {
        ListFleetAgentsUseCase useCase = new ListFleetAgentsUseCase(agents, tenants, admins);

        PageResult<AgentRecord> first = useCase.fleetPage(admin, new PageRequest(1, 1));
        PageResult<AgentRecord> second = useCase.fleetPage(admin, new PageRequest(2, 1));

        assertEquals(1, first.records().size(), "the page holds one machine");
        assertEquals(2, first.total(), "the fleet holds both");
        assertEquals(2, first.pages(), "the fleet is two pages long");
        assertEquals("edge-1", first.records().getFirst().name(), "the first page");
        assertEquals(
                "edge-2",
                second.records().getFirst().name(),
                "the second page holds the next machine - a page that always answered with the first row"
                        + " would never reach the rest of the fleet");
    }

    /** The same page for the ledger history. */
    @Test
    void theLedgerHistoryIsAPageToo() {
        upgrades.create(row(TenantId.STANDALONE, "u-1", now.minusSeconds(60)));
        upgrades.create(row(other, "u-2", now));
        ListAgentUpgradesUseCase useCase = new ListAgentUpgradesUseCase(upgrades, tenants, admins);

        PageResult<AgentUpgradeRecord> first = useCase.fleetPage(admin, null, new PageRequest(1, 1));
        PageResult<AgentUpgradeRecord> second = useCase.fleetPage(admin, null, new PageRequest(2, 1));

        assertEquals(1, first.records().size());
        assertEquals(2, first.total());
        assertEquals("u-2", first.records().getFirst().id(), "the newest first");
        assertEquals("u-1", second.records().getFirst().id(), "the second page holds the older attempt");
    }

    private static final class InMemoryAgents implements AgentStore {
        private final List<AgentRecord> agents;

        InMemoryAgents(AgentRecord... agents) {
            this.agents = List.of(agents);
        }

        @Override
        public void save(AgentRecord record) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            return agents.stream()
                    .filter(candidate ->
                            candidate.id().equals(id) && candidate.tenant().equals(tenant))
                    .findFirst();
        }

        @Override
        public Optional<AgentRecord> findByName(TenantId tenant, String name) {
            return Optional.empty();
        }

        @Override
        public List<AgentRecord> list(TenantId tenant) {
            return agents.stream()
                    .filter(agent -> agent.tenant().equals(tenant))
                    .toList();
        }

        @Override
        public List<AgentRecord> listRunners(TenantId tenant) {
            return List.of();
        }

        @Override
        public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {}

        @Override
        public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {}

        @Override
        public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {}

        @Override
        public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
            return false;
        }

        @Override
        public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
            return Optional.empty();
        }
    }

    private static final class InMemoryUpgrades implements AgentUpgradeStore {
        private final List<AgentUpgradeRecord> rows = new ArrayList<>();

        @Override
        public void create(AgentUpgradeRecord record) {
            rows.add(record);
        }

        @Override
        public boolean transition(
                TenantId tenant,
                String id,
                AgentUpgradeStatus expected,
                AgentUpgradeStatus next,
                String detail,
                String leaseOwner,
                Instant leaseExpiresAt,
                Instant now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean claim(
                TenantId tenant, String id, AgentUpgradeStatus expected, String owner, Instant now, Instant until) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void release(TenantId tenant, String id, String owner, Instant now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<AgentUpgradeRecord> find(TenantId tenant, String id) {
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant) && row.id().equals(id))
                    .findFirst();
        }

        @Override
        public List<AgentUpgradeRecord> listApplying(TenantId tenant, Instant olderThan) {
            return List.of();
        }

        @Override
        public List<AgentUpgradeRecord> listForAgent(TenantId tenant, AgentId agentId, int limit) {
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant) && row.agentId().equals(agentId))
                    .limit(limit)
                    .toList();
        }

        @Override
        public List<AgentUpgradeRecord> listRecent(TenantId tenant, int limit) {
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant))
                    .limit(limit)
                    .toList();
        }
    }

    private static final class FixedTenants implements TenantStore {
        private final List<TenantRecord> tenants;

        FixedTenants(TenantId... ids) {
            this.tenants = Arrays.stream(ids)
                    .map(id ->
                            new TenantRecord(id, "tenant", TenantStatus.ACTIVE, TenantVisibility.PUBLIC, Instant.EPOCH))
                    .toList();
        }

        @Override
        public void create(TenantId tenant, String displayName, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<String> displayNameOf(TenantId tenant) {
            return Optional.empty();
        }

        @Override
        public List<TenantRecord> listAll() {
            return tenants;
        }
    }

    private static final class FixedAdmins implements PlatformAdminStore {
        private final List<UUID> ids;

        FixedAdmins(UUID... ids) {
            this.ids = List.of(ids);
        }

        @Override
        public boolean exists(UUID userId) {
            return ids.contains(userId);
        }

        @Override
        public List<UUID> list() {
            return ids;
        }

        @Override
        public void grant(UUID userId, String actor, Instant now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void revokeUnlessLast(UUID userId) {
            throw new UnsupportedOperationException();
        }
    }
}
