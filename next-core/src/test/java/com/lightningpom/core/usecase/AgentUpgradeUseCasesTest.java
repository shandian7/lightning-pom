package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentLabel;
import com.lightningpom.core.agent.AgentLabelStore;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.AgentUpgradeRecord;
import com.lightningpom.core.agent.AgentUpgradeStatus;
import com.lightningpom.core.agent.AgentUpgradeStore;
import com.lightningpom.core.agent.AgentVersions;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.agent.UpgradeCohort;
import com.lightningpom.core.agent.UpgradeRolloutPolicy;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.TenantRecord;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.TenantVisibility;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.AgentUpgradeGateway;
import com.lightningpom.core.port.AgentUpgradePackageSource;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.security.RowScopeDeniedException;
import com.lightningpom.core.system.PackageCompatibility;
import com.lightningpom.protocol.AgentUpgradeApplyAck;
import com.lightningpom.protocol.AgentUpgradeOffer;
import com.lightningpom.protocol.AgentUpgradeOfferAck;
import com.lightningpom.protocol.AgentUpgradeReport;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.ProtocolVersion;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class AgentUpgradeUseCasesTest {

    private final Instant now = Instant.parse("2026-11-19T00:00:00Z");
    private final Principal owner =
            new Principal(UUID.randomUUID().toString(), TenantId.STANDALONE, Set.of(Role.OWNER));
    private final Principal admin = new Principal(UUID.randomUUID().toString(), TenantId.STANDALONE, Set.of());
    private final TenantId otherTenant = new TenantId(UUID.randomUUID());
    private final AgentId agentId = new AgentId(UUID.randomUUID());
    private final AgentId otherAgentId = new AgentId(UUID.randomUUID());
    private final AgentRecord agent =
            new AgentRecord(agentId, TenantId.STANDALONE, "edge-1", "aa", "1.0.0", now, now, null, SubjectKind.AGENT);
    private final AgentRecord foreign =
            new AgentRecord(otherAgentId, otherTenant, "edge-2", "bb", "1.0.0", now, now, null, SubjectKind.AGENT);
    private final InMemoryUpgrades upgrades = new InMemoryUpgrades();
    private final List<AuditEvent> audited = new ArrayList<>();
    private final FixedLabels labels = new FixedLabels();
    private UpgradeCohort cohort = UpgradeCohort.NONE;

    private AgentStore agents() {
        return new FixedAgentStore(agent, foreign);
    }

    private TenantStore tenants() {
        return new FixedTenants(otherTenant);
    }

    private PlatformAdminStore admins() {
        return new FixedAdmins(UUID.fromString(admin.id()));
    }

    private UnitOfWork unit() {
        return new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                return work.get();
            }
        };
    }

    private AuditRecorder audit() {
        return new AuditRecorder() {
            @Override
            public void append(AuditEvent event) {
                audited.add(event);
            }

            @Override
            public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
                return List.of();
            }

            @Override
            public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
                return List.of();
            }
        };
    }

    private AgentUpgradePrecheckUseCase precheck(AgentUpgradePackageSource source) {
        return new AgentUpgradePrecheckUseCase(
                agents(),
                upgrades,
                source,
                tenants(),
                admins(),
                audit(),
                unit(),
                new UpgradeRolloutPolicy(0.5, 5),
                cohort,
                labels);
    }

    private void failedAttempt(String version) {
        upgrades.create(new AgentUpgradeRecord(
                TenantId.STANDALONE,
                UUID.randomUUID().toString(),
                agentId,
                "agent-9.9.9.tar.gz",
                "1.0.0",
                version,
                "a".repeat(64),
                AgentUpgradeStatus.FAILED,
                "",
                null,
                null,
                "owner",
                now,
                now));
    }

    @Test
    void aVersionThatKeepsFailingPausesTheRollout() {
        for (int attempt = 0; attempt < 5; attempt++) {
            failedAttempt("9.9.9");
        }

        IllegalArgumentException paused = assertThrows(
                IllegalArgumentException.class,
                () -> precheck(new FakePackage(true, "9.9.9", null))
                        .precheck(owner, TenantId.STANDALONE, agentId, now));

        assertTrue(
                paused.getMessage().contains("paused"),
                "the refusal says the rollout stopped rather than failing silently: " + paused.getMessage());
    }

    @Test
    void aMachineOutsideTheCohortIsHeldBackRatherThanFailing() {
        cohort = UpgradeCohort.parse("rollout=canary");

        IllegalArgumentException held = assertThrows(
                IllegalArgumentException.class,
                () -> precheck(new FakePackage(true, "9.9.9", null))
                        .precheck(owner, TenantId.STANDALONE, agentId, now));

        assertTrue(
                held.getMessage().contains("held back"),
                "the refusal says the wave has not reached this machine: " + held.getMessage());
    }

    @Test
    void theCanaryLabelLetsTheMachineThrough() {
        cohort = UpgradeCohort.parse("rollout=canary");
        labels.add(agentId, "rollout", "canary");

        AgentUpgradeRecord record =
                precheck(new FakePackage(true, "9.9.9", null)).precheck(owner, TenantId.STANDALONE, agentId, now);

        assertEquals(AgentUpgradeStatus.PRECHECKED, record.status());
    }

    @Test
    void everyTenantUpgradeUseCaseHonoursTheAgentsRowScope() {
        AgentUpgradeRecord record =
                precheck(new FakePackage(true, "9.9.9", "9.9.9")).precheck(owner, TenantId.STANDALONE, agentId, now);
        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : ResourceType.values()) {
            scopes.put(type, ResolvedScope.all());
        }
        scopes.put(ResourceType.AGENT, new ResolvedScope(false, false, Set.of(otherAgentId.value())));
        PermissionContext.set(new PermissionSnapshot(
                RoleBasedAuthorizer.grantsOf(Role.OWNER), Set.of(), Set.of(), scopes, false, List.of()));
        AgentUpgradeStartUseCase start = new AgentUpgradeStartUseCase(
                agents(),
                upgrades,
                new FakePackage(true, "9.9.9", "9.9.9"),
                tenants(),
                admins(),
                new FakeGateway(),
                audit(),
                unit(),
                new AuditGapCounter());

        try {
            assertThrows(
                    RowScopeDeniedException.class,
                    () -> precheck(new FakePackage(true, "9.9.9", "9.9.9"))
                            .precheck(owner, TenantId.STANDALONE, agentId, now));
            assertThrows(
                    RowScopeDeniedException.class,
                    () -> new AgentUpgradeTargetUseCase(
                                    agents(), new FakePackage(true, "9.9.9", "9.9.9"), tenants(), admins())
                            .target(owner, TenantId.STANDALONE, agentId));
            assertThrows(
                    RowScopeDeniedException.class,
                    () -> new ListAgentUpgradesUseCase(upgrades, tenants(), admins())
                            .forAgent(owner, TenantId.STANDALONE, agentId, 10));
            assertThrows(
                    RowScopeDeniedException.class, () -> start.start(owner, TenantId.STANDALONE, record.id(), now));
        } finally {
            PermissionContext.clear();
        }
    }

    @Test
    void aValueThatIsNotALabelKeyIsRefusedRatherThanStoringATypo() {
        assertThrows(IllegalArgumentException.class, () -> UpgradeCohort.parse("a label with spaces"));
    }

    @Test
    void oneFailureIsNotAFailureRate() {
        failedAttempt("9.9.9");

        AgentUpgradeRecord record =
                precheck(new FakePackage(true, "9.9.9", null)).precheck(owner, TenantId.STANDALONE, agentId, now);

        assertEquals(
                AgentUpgradeStatus.PRECHECKED,
                record.status(),
                "a single failed attempt is below the sample the breaker needs, so the rollout continues");
    }

    @Test
    void aVerifiedPackageIsRecordedAsPrechecked() {
        AgentUpgradeRecord record =
                precheck(new FakePackage(true, "9.9.9", "9.9.9")).precheck(owner, TenantId.STANDALONE, agentId, now);

        assertEquals(AgentUpgradeStatus.PRECHECKED, record.status());
        assertEquals("1.0.0", record.fromVersion());
        assertEquals(
                record.id(),
                upgrades.find(TenantId.STANDALONE, record.id()).orElseThrow().id());
    }

    @Test
    void aBadSignatureOrAnOlderVersionIsRefused() {
        assertThrows(
                IllegalArgumentException.class,
                () -> precheck(new FakePackage(false, "9.9.9", "9.9.9"))
                        .precheck(owner, TenantId.STANDALONE, agentId, now));
        assertThrows(
                IllegalArgumentException.class,
                () -> precheck(new FakePackage(true, "0.9.0", "9.9.9"))
                        .precheck(owner, TenantId.STANDALONE, agentId, now));
    }

    /**
     * T311: a version this platform cannot read is a refusal with a reason, not a 500. The earlier
     * implementation read three numeric segments and threw on anything else, so {@code "1.2"} reached the
     * caller as a server error - and a minimum version misconfigured by one character broke <em>every</em>
     * precheck rather than the one that named it.
     */
    @Test
    void aVersionThatIsNotOneIsRefusedWithAReason() {
        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> precheck(new FakePackage(true, "1.2", "9.9.9"))
                        .precheck(owner, TenantId.STANDALONE, agentId, now));
        assertTrue(
                refused.getMessage().contains("not a version"),
                "the refusal names the problem: " + refused.getMessage());

        IllegalArgumentException gate = assertThrows(
                IllegalArgumentException.class,
                () -> precheck(new FakePackage(true, "9.9.9", "1.0"))
                        .precheck(owner, TenantId.STANDALONE, agentId, now));
        assertTrue(gate.getMessage().contains("minimum version"), "a misconfigured gate says so: " + gate.getMessage());
    }

    /**
     * T311: one row is one attempt, and an attempt drives an agent for minutes. Two control-plane
     * instances reading the same PRECHECKED row used to both drive it - each pushing the package and each
     * sending the apply - while the ledger kept a single row for two attempts.
     */
    @Test
    void aPackageBuiltForAnotherProtocolIsRefusedByName() {
        // 2.0 is this platform's own range, so the mismatch has to come from a major it does not speak.
        PackageCompatibility elsewhere =
                new PackageCompatibility(new ProtocolVersion(3, 0), new ProtocolVersion(3, 99), null);

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> precheck(new FakePackage(true, "9.9.9", null, elsewhere))
                        .precheck(owner, TenantId.STANDALONE, agentId, now));

        assertTrue(
                refused.getMessage().contains("protocol"),
                "the refusal says which side is out of range: " + refused.getMessage());
    }

    @Test
    void aPackageThatWillNotInstallOverThisMachineIsRefused() {
        // The package speaks this platform's protocol but was built to move machines that are already newer
        // than this one, which is the agent at 1.0.0 in this fixture.
        PackageCompatibility tooNewToMoveFrom =
                new PackageCompatibility(new ProtocolVersion(2, 0), new ProtocolVersion(2, 99), "2.0.0");

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> precheck(new FakePackage(true, "9.9.9", null, tooNewToMoveFrom))
                        .precheck(owner, TenantId.STANDALONE, agentId, now));

        assertTrue(
                refused.getMessage().contains("cannot be installed over"),
                "the refusal names the machine as too old: " + refused.getMessage());
    }

    @Test
    void aSecondDriverRefusesTheRowTheFirstOneHolds() {
        AgentUpgradeRecord record =
                precheck(new FakePackage(true, "9.9.9", "9.9.9")).precheck(owner, TenantId.STANDALONE, agentId, now);
        FakeGateway gateway = new FakeGateway();
        AgentUpgradeStartUseCase start = new AgentUpgradeStartUseCase(
                agents(),
                upgrades,
                new FakePackage(true, "9.9.9", "9.9.9"),
                tenants(),
                admins(),
                gateway,
                audit(),
                unit(),
                new AuditGapCounter());

        // The lease is taken and not released, as if a driver were still working on it.
        assertTrue(
                upgrades.claim(
                        TenantId.STANDALONE,
                        record.id(),
                        AgentUpgradeStatus.PRECHECKED,
                        "control-plane:other",
                        now,
                        now.plusSeconds(600)),
                "the lease is taken");

        assertThrows(
                IllegalStateException.class,
                () -> start.start(owner, TenantId.STANDALONE, record.id(), now),
                "a second driver refuses the row");
        assertEquals(0, gateway.offers, "the second driver never touched the agent");
    }

    /**
     * T311: an attempt that fails on the way has to leave the ledger saying so. The row used to stay
     * PRECHECKED with an empty detail, so the read face never showed a failure - and the same attempt
     * could be posted again, which is the silent retry the design forbids.
     */
    @Test
    void aFailedDriveLeavesTheLedgerSayingFailedAndTheAttemptOnRecord() {
        AgentUpgradeRecord record =
                precheck(new FakePackage(true, "9.9.9", "9.9.9")).precheck(owner, TenantId.STANDALONE, agentId, now);
        FakeGateway gateway = new FakeGateway();
        gateway.failOnOffer = true;
        AgentUpgradeStartUseCase start = new AgentUpgradeStartUseCase(
                agents(),
                upgrades,
                new FakePackage(true, "9.9.9", "9.9.9"),
                tenants(),
                admins(),
                gateway,
                audit(),
                unit(),
                new AuditGapCounter());

        assertThrows(IllegalStateException.class, () -> start.start(owner, TenantId.STANDALONE, record.id(), now));

        AgentUpgradeRecord failed =
                upgrades.find(TenantId.STANDALONE, record.id()).orElseThrow();
        assertEquals(AgentUpgradeStatus.FAILED, failed.status(), "the row says the attempt failed");
        assertTrue(failed.detail().contains("could not be reached"), "the row says why: " + failed.detail());
        assertTrue(
                audited.stream().anyMatch(event -> event.action().equals(AgentUpgradeStartUseCase.VERB)),
                "the attempt is in the audit chain");
    }

    /**
     * The row is already STAGED when {@code apply} runs. An apply that fails there must move it to FAILED from
     * the state it is actually in, not from the precheck snapshot - the latter misses and leaves the ledger in
     * STAGED forever.
     */
    @Test
    void anApplyThatFailsAfterStagingLeavesTheLedgerFailedNotStaged() {
        AgentUpgradeRecord record =
                precheck(new FakePackage(true, "9.9.9", "9.9.9")).precheck(owner, TenantId.STANDALONE, agentId, now);
        FakeGateway gateway = new FakeGateway();
        gateway.failOnApply = true;
        AgentUpgradeStartUseCase start = new AgentUpgradeStartUseCase(
                agents(),
                upgrades,
                new FakePackage(true, "9.9.9", "9.9.9"),
                tenants(),
                admins(),
                gateway,
                audit(),
                unit(),
                new AuditGapCounter());

        assertThrows(IllegalStateException.class, () -> start.start(owner, TenantId.STANDALONE, record.id(), now));

        AgentUpgradeRecord failed =
                upgrades.find(TenantId.STANDALONE, record.id()).orElseThrow();
        assertEquals(AgentUpgradeStatus.FAILED, failed.status(), "a failed apply must not leave the row STAGED");
        assertTrue(failed.detail().contains("could not be applied"), failed.detail());
    }

    /**
     * T311: the transition's return value is the lock. A transition that matched nothing means another
     * writer moved the row, and carrying on would drive an agent against a ledger that says something else.
     */
    @Test
    void aTransitionThatMatchedNothingStopsTheDrive() {
        AgentUpgradeRecord record =
                precheck(new FakePackage(true, "9.9.9", "9.9.9")).precheck(owner, TenantId.STANDALONE, agentId, now);
        FakeGateway gateway = new FakeGateway();
        AgentUpgradeStartUseCase start = new AgentUpgradeStartUseCase(
                agents(),
                upgrades,
                new FakePackage(true, "9.9.9", "9.9.9"),
                tenants(),
                admins(),
                gateway,
                audit(),
                unit(),
                new AuditGapCounter());
        // Another writer moves the row while this one is driving it.
        upgrades.claim(
                TenantId.STANDALONE,
                record.id(),
                AgentUpgradeStatus.PRECHECKED,
                "control-plane:other",
                now,
                now.plusSeconds(600));
        upgrades.transition(
                TenantId.STANDALONE,
                record.id(),
                AgentUpgradeStatus.PRECHECKED,
                AgentUpgradeStatus.FAILED,
                "moved by someone else",
                null,
                null,
                now);

        assertThrows(IllegalStateException.class, () -> start.start(owner, TenantId.STANDALONE, record.id(), now));
        assertEquals(0, gateway.offers, "the drive stopped before it touched the agent");
    }

    @Test
    void startDrivesOfferPushAndApplyAndEndsApplying() {
        AgentUpgradeRecord record =
                precheck(new FakePackage(true, "9.9.9", "9.9.9")).precheck(owner, TenantId.STANDALONE, agentId, now);
        FakeGateway gateway = new FakeGateway();
        AgentUpgradeStartUseCase start = new AgentUpgradeStartUseCase(
                agents(),
                upgrades,
                new FakePackage(true, "9.9.9", "9.9.9"),
                tenants(),
                admins(),
                gateway,
                audit(),
                unit(),
                new AuditGapCounter());

        AgentUpgradeRecord done = start.start(owner, TenantId.STANDALONE, record.id(), now);

        assertEquals(AgentUpgradeStatus.APPLYING, done.status());
        assertEquals(1, gateway.offers);
        assertEquals(1, gateway.pushes);
        assertEquals(1, gateway.applies);
    }

    @Test
    void aPlatformAdminPrechecksAMachineInAnotherTenantAndTheRowLandsThere() {
        AgentUpgradeRecord record = precheck(new FakePackage(true, "9.9.9", "9.9.9"))
                .precheck(admin, TenantId.STANDALONE, otherAgentId, now);

        assertEquals(otherTenant, record.tenant());
        assertTrue(
                audited.stream().anyMatch(event -> event.tenant().equals(otherTenant)),
                "the machine's own tenant chain carries the attempt");
        assertTrue(
                audited.stream().anyMatch(event -> event.tenant().equals(TenantId.STANDALONE)),
                "the platform's chain carries the attempt too");
        assertEquals(
                record.id(),
                upgrades.find(otherTenant, record.id()).orElseThrow().id());
    }

    @Test
    void aTenantOwnerOrAPlainCallerCannotDriveAnotherTenantsMachine() {
        assertThrows(
                AuthorizationException.class,
                () -> precheck(new FakePackage(true, "9.9.9", "9.9.9"))
                        .precheck(owner, TenantId.STANDALONE, otherAgentId, now));
        Principal nobody = new Principal(UUID.randomUUID().toString(), TenantId.STANDALONE, Set.of());
        assertThrows(
                AuthorizationException.class,
                () -> precheck(new FakePackage(true, "9.9.9", "9.9.9"))
                        .precheck(nobody, TenantId.STANDALONE, otherAgentId, now));
    }

    @Test
    void aPlatformAdminDrivesAnotherTenantsUpgradeFromTheFleetView() {
        AgentUpgradeRecord record = precheck(new FakePackage(true, "9.9.9", "9.9.9"))
                .precheck(admin, TenantId.STANDALONE, otherAgentId, now);
        FakeGateway gateway = new FakeGateway();
        AgentUpgradeStartUseCase start = new AgentUpgradeStartUseCase(
                agents(),
                upgrades,
                new FakePackage(true, "9.9.9", "9.9.9"),
                tenants(),
                admins(),
                gateway,
                audit(),
                unit(),
                new AuditGapCounter());

        AgentUpgradeRecord done = start.start(admin, TenantId.STANDALONE, record.id(), now);

        assertEquals(AgentUpgradeStatus.APPLYING, done.status());
        assertEquals(1, gateway.applies);
        // Two chains carry every fact: the machine's own tenant and the platform's. The machine's line
        // is the one that names the machine's tenant.
        assertTrue(
                audited.stream().anyMatch(event -> event.tenant().equals(otherTenant)),
                "the machine's own tenant chain carries the attempt");
        assertTrue(
                audited.stream().anyMatch(event -> event.tenant().equals(TenantId.STANDALONE)),
                "the platform's chain carries the attempt too");
    }

    @Test
    void aTenantOwnerCannotStartAnotherTenantsUpgrade() {
        AgentUpgradeRecord record = precheck(new FakePackage(true, "9.9.9", "9.9.9"))
                .precheck(admin, TenantId.STANDALONE, otherAgentId, now);
        AgentUpgradeStartUseCase start = new AgentUpgradeStartUseCase(
                agents(),
                upgrades,
                new FakePackage(true, "9.9.9", "9.9.9"),
                tenants(),
                new FixedAdmins(),
                new FakeGateway(),
                audit(),
                unit(),
                new AuditGapCounter());

        assertThrows(AuthorizationException.class, () -> start.start(owner, TenantId.STANDALONE, record.id(), now));
    }

    private final class FakePackage implements AgentUpgradePackageSource {
        private final boolean valid;
        private final String version;
        private final String min;
        private final PackageCompatibility compatibility;

        FakePackage(boolean valid, String version, String min) {
            this(valid, version, min, null);
        }

        FakePackage(boolean valid, String version, String min, PackageCompatibility compatibility) {
            this.valid = valid;
            this.version = version;
            this.min = min;
            this.compatibility = compatibility;
        }

        @Override
        public Optional<PackageCompatibility> compatibility() {
            return Optional.ofNullable(compatibility);
        }

        @Override
        public String version() {
            return version;
        }

        @Override
        public byte[] bytes() {
            return "package".getBytes();
        }

        @Override
        public byte[] signature() {
            return new byte[64];
        }

        @Override
        public String packageName() {
            return "agent-9.9.9.tar.gz";
        }

        @Override
        public String sha256Hex(byte[] bytes) {
            return "a".repeat(64);
        }

        @Override
        public String minVersion() {
            return min;
        }

        @Override
        public boolean verify(byte[] bytes, byte[] signature) {
            return valid;
        }

        @Override
        public int compareVersions(String left, String right) {
            return AgentVersions.compare(left, right);
        }

        @Override
        public AgentUpgradeOffer offer(
                String upgradeId, String transferId, String toVersion, byte[] bytes, byte[] signature) {
            return new AgentUpgradeOffer(
                    upgradeId,
                    transferId,
                    packageName(),
                    toVersion,
                    bytes.length,
                    OpaqueBytes.of(new byte[32]),
                    OpaqueBytes.of(new byte[64]),
                    OpaqueBytes.of(new byte[44]));
        }
    }

    private static final class FakeGateway implements AgentUpgradeGateway {
        int offers;
        int pushes;
        int applies;
        boolean failOnOffer;
        boolean failOnApply;

        @Override
        public AgentUpgradeOfferAck offer(AgentRecord agent, AgentUpgradeOffer offer) {
            if (failOnOffer) {
                throw new IllegalStateException("the session is gone");
            }
            offers++;
            return AgentUpgradeOfferAck.accept(offer.upgradeId());
        }

        @Override
        public AgentUpgradeReport push(AgentRecord agent, AgentUpgradeOffer offer, byte[] packageBytes) {
            pushes++;
            return AgentUpgradeReport.staged(offer.upgradeId());
        }

        @Override
        public AgentUpgradeApplyAck apply(AgentRecord agent, String upgradeId) {
            if (failOnApply) {
                throw new IllegalStateException("the agent went away after staging");
            }
            applies++;
            return AgentUpgradeApplyAck.exiting(upgradeId);
        }
    }

    private static final class FixedAgentStore implements AgentStore {
        private final List<AgentRecord> agents;

        FixedAgentStore(AgentRecord... agents) {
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
            for (int i = 0; i < rows.size(); i++) {
                AgentUpgradeRecord row = rows.get(i);
                if (row.id().equals(id) && row.tenant().equals(tenant) && row.status() == expected) {
                    rows.set(
                            i,
                            new AgentUpgradeRecord(
                                    row.tenant(),
                                    row.id(),
                                    row.agentId(),
                                    row.packageName(),
                                    row.fromVersion(),
                                    row.toVersion(),
                                    row.packageSha256(),
                                    next,
                                    detail,
                                    leaseOwner,
                                    leaseExpiresAt,
                                    row.createdBy(),
                                    row.createdAt(),
                                    now));
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean claim(
                TenantId tenant, String id, AgentUpgradeStatus expected, String owner, Instant now, Instant until) {
            for (int i = 0; i < rows.size(); i++) {
                AgentUpgradeRecord row = rows.get(i);
                if (row.id().equals(id)
                        && row.tenant().equals(tenant)
                        && row.status() == expected
                        && (row.leaseOwner() == null
                                || row.leaseExpiresAt() == null
                                || !row.leaseExpiresAt().isAfter(now)
                                || row.leaseOwner().equals(owner))) {
                    rows.set(
                            i,
                            new AgentUpgradeRecord(
                                    row.tenant(),
                                    row.id(),
                                    row.agentId(),
                                    row.packageName(),
                                    row.fromVersion(),
                                    row.toVersion(),
                                    row.packageSha256(),
                                    row.status(),
                                    row.detail(),
                                    owner,
                                    until,
                                    row.createdBy(),
                                    row.createdAt(),
                                    now));
                    return true;
                }
            }
            return false;
        }

        @Override
        public void release(TenantId tenant, String id, String owner, Instant now) {
            for (int i = 0; i < rows.size(); i++) {
                AgentUpgradeRecord row = rows.get(i);
                if (row.id().equals(id) && row.tenant().equals(tenant) && owner.equals(row.leaseOwner())) {
                    rows.set(
                            i,
                            new AgentUpgradeRecord(
                                    row.tenant(),
                                    row.id(),
                                    row.agentId(),
                                    row.packageName(),
                                    row.fromVersion(),
                                    row.toVersion(),
                                    row.packageSha256(),
                                    row.status(),
                                    row.detail(),
                                    null,
                                    null,
                                    row.createdBy(),
                                    row.createdAt(),
                                    now));
                }
            }
        }

        @Override
        public Optional<AgentUpgradeRecord> find(TenantId tenant, String id) {
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant) && row.id().equals(id))
                    .findFirst();
        }

        @Override
        public List<AgentUpgradeRecord> listApplying(TenantId tenant, Instant olderThan) {
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant)
                            && row.status() == AgentUpgradeStatus.APPLYING
                            && !row.updatedAt().isAfter(olderThan))
                    .toList();
        }

        @Override
        public List<AgentUpgradeRecord> listForAgent(TenantId tenant, AgentId agentId, int limit) {
            return rows.stream()
                    .filter(row -> row.agentId().equals(agentId))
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

    private final class FixedLabels implements AgentLabelStore {
        private final List<AgentLabel> rows = new ArrayList<>();

        void add(AgentId target, String key, String value) {
            rows.add(new AgentLabel(TenantId.STANDALONE, target, key, value, now));
        }

        @Override
        public List<AgentLabel> list(TenantId tenant, AgentId target) {
            return rows.stream().filter(label -> label.agentId().equals(target)).toList();
        }

        @Override
        public List<AgentLabel> listAll(TenantId tenant, ResolvedScope scope, String callerId) {
            return List.of();
        }

        @Override
        public void save(AgentLabel label) {
            rows.add(label);
        }

        @Override
        public boolean delete(TenantId tenant, AgentId target, String key) {
            return rows.removeIf(
                    label -> label.agentId().equals(target) && label.key().equals(key));
        }
    }

    private static final class FixedTenants implements TenantStore {
        private final List<TenantRecord> tenants;

        FixedTenants(TenantId... ids) {
            this.tenants = Arrays.stream(ids)
                    .map(id -> new TenantRecord(id, "tenant", TenantStatus.ACTIVE, TenantVisibility.PUBLIC, now()))
                    .toList();
        }

        private static Instant now() {
            return Instant.parse("2026-11-19T00:00:00Z");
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
