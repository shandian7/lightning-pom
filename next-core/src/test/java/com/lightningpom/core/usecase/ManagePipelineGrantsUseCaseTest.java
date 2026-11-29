package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineDefinition;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineGrantInvalidException;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * §17.8.2 mirror lifecycle: the downstream tenant files an INBOUND application, the counterparty's
 * approval files the OUTBOUND mirror under the same grant id, and a revoke from either side disables
 * both. Every write audits both tenants.
 */
class ManagePipelineGrantsUseCaseTest {

    private static final TenantId DOWNSTREAM = new TenantId(UUID.randomUUID());
    private static final TenantId UPSTREAM = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");
    private static final Principal OWNER_DOWNSTREAM = new Principal("owner-d", DOWNSTREAM, Set.of(Role.OWNER));
    private static final Principal OWNER_UPSTREAM = new Principal("owner-u", UPSTREAM, Set.of(Role.OWNER));

    private static PipelineFeatures crossTenantFeatures() {
        return new PipelineFeatures(true, true, true, true, true, true, true, true, true, false, false);
    }

    private static PipelineFeatures grantsDisabled() {
        return new PipelineFeatures(true, true, true, true, true, true, true, true, false, false, false);
    }

    private static PipelineDefinition definition(TenantId tenant, boolean enabled) {
        return new PipelineDefinition(
                UUID.randomUUID(),
                tenant.value(),
                "definition-" + UUID.randomUUID().toString().substring(0, 8),
                "",
                enabled,
                1,
                1,
                "owner",
                NOW,
                "owner",
                NOW,
                null,
                List.of(),
                new PipelineDefinitionOptions(1, 8, 100, null, 86400, List.of(), null));
    }

    private static ManagePipelineGrantsUseCase.GrantRequest inbound(
            UUID upstreamDefinitionId, UUID downstreamDefinitionId) {
        return new ManagePipelineGrantsUseCase.GrantRequest(
                PipelineGrant.Direction.INBOUND,
                UPSTREAM.value(),
                upstreamDefinitionId,
                downstreamDefinitionId,
                null,
                null,
                null);
    }

    @Test
    void filesAnInboundApplicationWithDefaultTriggerScope() {
        Fixture fixture = new Fixture(crossTenantFeatures());
        PipelineDefinition downstream = fixture.addDefinition(DOWNSTREAM, true);
        UUID upstreamDefinitionId = fixture.addDefinition(UPSTREAM, true).id();
        PipelineGrant grant = fixture.useCase.create(
                OWNER_DOWNSTREAM, DOWNSTREAM, inbound(upstreamDefinitionId, downstream.id()), NOW);
        assertEquals(PipelineGrant.Direction.INBOUND, grant.direction());
        assertEquals(Set.of(PipelineGrant.Scope.TRIGGER), grant.scopes());
        assertTrue(grant.enabled());
        assertEquals(List.of("pipeline.grant.create"), fixture.audit.actions);
    }

    @Test
    void rejectsSameTenantUnknownCounterpartyAndPastExpiry() {
        Fixture fixture = new Fixture(crossTenantFeatures());
        PipelineDefinition downstream = fixture.addDefinition(DOWNSTREAM, true);
        assertThrows(
                PipelineGrantInvalidException.class,
                () -> fixture.useCase.create(
                        OWNER_DOWNSTREAM,
                        DOWNSTREAM,
                        new ManagePipelineGrantsUseCase.GrantRequest(
                                PipelineGrant.Direction.INBOUND,
                                DOWNSTREAM.value(),
                                UUID.randomUUID(),
                                downstream.id(),
                                null,
                                null,
                                null),
                        NOW));
        // An unknown counterparty tenant never resolves in the registry.
        assertThrows(
                PipelineGrantInvalidException.class,
                () -> fixture.useCase.create(
                        OWNER_DOWNSTREAM,
                        DOWNSTREAM,
                        new ManagePipelineGrantsUseCase.GrantRequest(
                                PipelineGrant.Direction.INBOUND,
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                downstream.id(),
                                null,
                                null,
                                null),
                        NOW));
        assertThrows(
                PipelineGrantInvalidException.class,
                () -> fixture.useCase.create(
                        OWNER_DOWNSTREAM,
                        DOWNSTREAM,
                        new ManagePipelineGrantsUseCase.GrantRequest(
                                PipelineGrant.Direction.INBOUND,
                                UPSTREAM.value(),
                                UUID.randomUUID(),
                                downstream.id(),
                                null,
                                null,
                                NOW.toEpochMilli() - 1),
                        NOW));
    }

    @Test
    void refusesToWriteWhileTheFeatureGateIsClosed() {
        Fixture fixture = new Fixture(grantsDisabled());
        PipelineDefinition downstream = fixture.addDefinition(DOWNSTREAM, true);
        UUID upstreamDefinitionId = fixture.addDefinition(UPSTREAM, true).id();
        assertThrows(
                PipelineGrantInvalidException.class,
                () -> fixture.useCase.create(
                        OWNER_DOWNSTREAM, DOWNSTREAM, inbound(upstreamDefinitionId, downstream.id()), NOW));
    }

    @Test
    void approvalFilesTheCounterpartyMirrorAndAuditsBothTenants() {
        Fixture fixture = new Fixture(crossTenantFeatures());
        PipelineDefinition downstream = fixture.addDefinition(DOWNSTREAM, true);
        UUID upstreamDefinitionId = fixture.addDefinition(UPSTREAM, true).id();
        PipelineGrant application = fixture.useCase.create(
                OWNER_DOWNSTREAM, DOWNSTREAM, inbound(upstreamDefinitionId, downstream.id()), NOW);
        PipelineGrant mirror = fixture.useCase.approve(OWNER_UPSTREAM, UPSTREAM, application.id(), NOW.plusSeconds(1));
        assertEquals(PipelineGrant.Direction.OUTBOUND, mirror.direction());
        assertEquals(UPSTREAM.value(), mirror.tenantId());
        assertEquals(DOWNSTREAM.value(), mirror.counterpartyTenantId());
        assertNotNull(mirror.approvedBy());
        PipelineGrant origin = fixture.grants.rows.get(application.id()).stream()
                .filter(row -> row.tenantId().equals(DOWNSTREAM.value()))
                .findFirst()
                .orElseThrow();
        assertNotNull(origin.approvedBy());
        assertEquals(
                2,
                fixture.audit.actions.stream()
                        .filter("pipeline.grant.approve"::equals)
                        .count());
        assertEquals(3, fixture.audit.actions.size());
    }

    @Test
    void approvingTwiceReturnsTheExistingMirror() {
        Fixture fixture = new Fixture(crossTenantFeatures());
        PipelineDefinition downstream = fixture.addDefinition(DOWNSTREAM, true);
        UUID upstreamDefinitionId = fixture.addDefinition(UPSTREAM, true).id();
        PipelineGrant application = fixture.useCase.create(
                OWNER_DOWNSTREAM, DOWNSTREAM, inbound(upstreamDefinitionId, downstream.id()), NOW);
        PipelineGrant first = fixture.useCase.approve(OWNER_UPSTREAM, UPSTREAM, application.id(), NOW);
        PipelineGrant second = fixture.useCase.approve(OWNER_UPSTREAM, UPSTREAM, application.id(), NOW.plusSeconds(5));
        assertEquals(first.id(), second.id());
        assertEquals(
                2,
                fixture.audit.actions.stream()
                        .filter("pipeline.grant.approve"::equals)
                        .count());
    }

    @Test
    void approvalFailsWhenTheCounterpartyDefinitionIsUnknownOrDisabled() {
        Fixture fixture = new Fixture(crossTenantFeatures());
        PipelineDefinition downstream = fixture.addDefinition(DOWNSTREAM, true);
        fixture.knowTenant(UPSTREAM);
        PipelineGrant application =
                fixture.useCase.create(OWNER_DOWNSTREAM, DOWNSTREAM, inbound(UUID.randomUUID(), downstream.id()), NOW);
        // The counterparty definition id is unresolvable at filing time and only validated here.
        assertThrows(
                PipelineGrantInvalidException.class,
                () -> fixture.useCase.approve(OWNER_UPSTREAM, UPSTREAM, application.id(), NOW));
        fixture.addDefinition(UPSTREAM, false);
        assertThrows(
                PipelineGrantInvalidException.class,
                () -> fixture.useCase.approve(OWNER_UPSTREAM, UPSTREAM, application.id(), NOW));
    }

    @Test
    void revokeFromOneSideDisablesBothMirrorsAndAuditsBoth() {
        Fixture fixture = new Fixture(crossTenantFeatures());
        PipelineDefinition downstream = fixture.addDefinition(DOWNSTREAM, true);
        UUID upstreamDefinitionId = fixture.addDefinition(UPSTREAM, true).id();
        PipelineGrant application = fixture.useCase.create(
                OWNER_DOWNSTREAM, DOWNSTREAM, inbound(upstreamDefinitionId, downstream.id()), NOW);
        fixture.useCase.approve(OWNER_UPSTREAM, UPSTREAM, application.id(), NOW.plusSeconds(1));
        PipelineGrant revoked = fixture.useCase.revoke(OWNER_UPSTREAM, UPSTREAM, application.id(), NOW.plusSeconds(2));
        assertFalse(revoked.enabled());
        for (PipelineGrant row : fixture.grants.rows.get(application.id())) {
            assertFalse(row.enabled(), "both mirrors must be disabled");
        }
        assertEquals(
                2,
                fixture.audit.actions.stream()
                        .filter("pipeline.grant.revoke"::equals)
                        .count());
    }

    @Test
    void revokeOfAnUnknownGrantIsANotFound() {
        Fixture fixture = new Fixture(crossTenantFeatures());
        assertThrows(
                PipelineNotFoundException.class,
                () -> fixture.useCase.revoke(OWNER_DOWNSTREAM, DOWNSTREAM, UUID.randomUUID(), NOW));
    }

    private static final class Fixture {
        private final Grants grants = new Grants();
        private final Definitions definitions = new Definitions();
        private final Tenants tenants = new Tenants();
        private final RecordingAudit audit = new RecordingAudit();
        private final ManagePipelineGrantsUseCase useCase;

        Fixture(PipelineFeatures features) {
            this.useCase = new ManagePipelineGrantsUseCase(
                    grants.proxy, definitions.proxy, tenants.proxy, features, audit, NoTransactionUnitOfWork.INSTANCE);
        }

        void knowTenant(TenantId tenant) {
            tenants.known.add(tenant.value());
        }

        PipelineDefinition addDefinition(TenantId tenant, boolean enabled) {
            tenants.known.add(tenant.value());
            PipelineDefinition definition = definition(tenant, enabled);
            definitions.rows.put(definition.id(), definition);
            return definition;
        }
    }

    private static final class Grants implements InvocationHandler {
        private final PipelineGrantStore proxy = proxy(PipelineGrantStore.class, this);
        private final Map<UUID, List<PipelineGrant>> rows = new HashMap<>();

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "find" ->
                    rows.getOrDefault(args[1], List.of()).stream()
                            .filter(grant -> grant.tenantId().equals(args[0]))
                            .findFirst();
                case "findByCounterparty" ->
                    rows.getOrDefault(args[1], List.of()).stream()
                            .filter(grant -> grant.counterpartyTenantId().equals(args[0]))
                            .findFirst();
                case "findByScope" ->
                    rows.values().stream()
                            .flatMap(List::stream)
                            .filter(grant -> grant.tenantId().equals(args[0])
                                    && grant.direction() == args[1]
                                    && grant.counterpartyTenantId().equals(args[2])
                                    && grant.upstreamDefinitionId().equals(args[3])
                                    && grant.downstreamDefinitionId().equals(args[4]))
                            .findFirst();
                case "liveTowards" ->
                    rows.values().stream()
                            .flatMap(List::stream)
                            .filter(grant -> grant.tenantId().equals(args[0])
                                    && grant.counterpartyTenantId().equals(args[1]))
                            .toList();
                case "create" -> {
                    PipelineGrant grant = (PipelineGrant) args[0];
                    rows.computeIfAbsent(grant.id(), ignored -> new ArrayList<>())
                            .add(grant);
                    yield grant;
                }
                case "update" -> {
                    PipelineGrant grant = (PipelineGrant) args[0];
                    List<PipelineGrant> mirrors = rows.get(grant.id());
                    mirrors.removeIf(row -> row.tenantId().equals(grant.tenantId()));
                    mirrors.add(grant);
                    yield true;
                }
                case "grants" -> PageResult.of(List.of(), 0, (PageRequest) args[3]);
                default -> throw new UnsupportedOperationException(method.getName());
            };
        }
    }

    private static final class Definitions implements InvocationHandler {
        private final Map<UUID, PipelineDefinition> rows = new HashMap<>();
        private final PipelineStore proxy = proxy(PipelineStore.class, this);

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.getName().equals("findDefinition")) {
                return Optional.ofNullable(rows.get(args[1]))
                        .filter(row -> row.tenantId().equals(args[0]));
            }
            throw new UnsupportedOperationException(method.getName());
        }
    }

    private static final class Tenants implements InvocationHandler {
        private final Set<UUID> known = new HashSet<>();
        private final com.lightningpom.core.identity.TenantStore proxy =
                proxy(com.lightningpom.core.identity.TenantStore.class, this);

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.getName().equals("displayNameOf")) {
                UUID id = args[0] instanceof TenantId tenant ? tenant.value() : (UUID) args[0];
                return known.contains(id)
                        ? Optional.of("tenant-" + id.toString().substring(0, 8))
                        : Optional.empty();
            }
            throw new UnsupportedOperationException(method.getName());
        }
    }

    private static final class RecordingAudit implements AuditRecorder {
        private final List<String> actions = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            actions.add(event.action());
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
