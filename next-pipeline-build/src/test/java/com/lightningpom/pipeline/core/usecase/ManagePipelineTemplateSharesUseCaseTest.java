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
package com.lightningpom.pipeline.core.usecase;

import static com.lightningpom.core.pipeline.PipelineTemplateShare.Scope;
import static com.lightningpom.core.pipeline.PipelineTemplateShareStore.Direction;
import static com.lightningpom.core.pipeline.PipelineTemplateShareStore.State;
import static com.lightningpom.pipeline.core.pipeline.PipelineTemplatePortability.Binding;
import static com.lightningpom.pipeline.core.pipeline.PipelineTemplatePortability.ResourceType;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTemplateBindingInvalidException;
import com.lightningpom.core.pipeline.PipelineTemplateShare;
import com.lightningpom.core.pipeline.PipelineTemplateShareStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDraft;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplate;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplatePortability;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplateStore;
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
 * §17.7.5/§17.10.4: an owner files a share, the recipient approves it, either side revokes, and
 * instantiation binds every placeholder to a live resource of the receiving tenant before the
 * definition is created. Both tenants audit every write.
 */
class ManagePipelineTemplateSharesUseCaseTest {

    private static final TenantId OWNER = new TenantId(UUID.randomUUID());
    private static final TenantId GRANTEE = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");
    private static final Principal OWNER_PRINCIPAL = new Principal("owner", OWNER, Set.of(Role.OWNER));
    private static final Principal GRANTEE_PRINCIPAL = new Principal("grantee", GRANTEE, Set.of(Role.OWNER));

    private static PipelineFeatures enabled() {
        return new PipelineFeatures(true, true, true, true, true, true, true, true, true, true, false);
    }

    private static PipelineFeatures templatesDisabled() {
        return new PipelineFeatures(true, true, true, true, true, true, true, true, true, false, false);
    }

    private static PipelineTemplate template(TenantId tenant) {
        PipelineStageSnapshot build = new PipelineStageSnapshot(
                "build",
                PipelineStageKind.BUILD,
                0,
                1,
                PipelineStageConfig.build(UUID.randomUUID()),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                PipelineStageOrchestration.empty());
        PipelineStageSnapshot notify = new PipelineStageSnapshot(
                "notify",
                PipelineStageKind.NOTIFY,
                1,
                1,
                PipelineStageConfig.notify(UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of()),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                PipelineStageOrchestration.empty());
        return new PipelineTemplate(
                UUID.randomUUID(),
                tenant.value(),
                "shared-train",
                "",
                1,
                List.of(build, notify),
                "owner",
                "owner",
                NOW,
                NOW,
                null,
                new PipelineDefinitionOptions(2, 8, 100, PipelineFailurePolicy.STOP_PIPELINE, 86400, List.of(), null));
    }

    @Test
    void filesAShareWithDefaultReadScopeAndAuditsTheOwner() {
        Fixture fixture = new Fixture(enabled());
        PipelineTemplate template = fixture.addTemplate(OWNER);
        PipelineTemplateShare share =
                fixture.useCase.create(OWNER_PRINCIPAL, OWNER, template.id(), GRANTEE.value(), null, null, NOW);
        assertEquals(Set.of(Scope.READ), share.scopes());
        assertTrue(share.enabled());
        assertFalse(share.approved());
        assertEquals(List.of("pipeline.template.share"), fixture.audit.actions());
    }

    @Test
    void rejectsSameTenantUnknownGranteePastExpiryAndDuplicates() {
        Fixture fixture = new Fixture(enabled());
        PipelineTemplate template = fixture.addTemplate(OWNER);
        assertThrows(
                PipelineTemplateBindingInvalidException.class,
                () -> fixture.useCase.create(OWNER_PRINCIPAL, OWNER, template.id(), OWNER.value(), null, null, NOW));
        assertThrows(
                PipelineTemplateBindingInvalidException.class,
                () -> fixture.useCase.create(
                        OWNER_PRINCIPAL, OWNER, template.id(), UUID.randomUUID(), null, null, NOW));
        assertThrows(
                PipelineTemplateBindingInvalidException.class,
                () -> fixture.useCase.create(
                        OWNER_PRINCIPAL, OWNER, template.id(), GRANTEE.value(), null, NOW.toEpochMilli() - 1, NOW));
        fixture.useCase.create(OWNER_PRINCIPAL, OWNER, template.id(), GRANTEE.value(), null, null, NOW);
        assertThrows(
                com.lightningpom.core.pipeline.PipelineConflictException.class,
                () -> fixture.useCase.create(OWNER_PRINCIPAL, OWNER, template.id(), GRANTEE.value(), null, null, NOW));
    }

    @Test
    void refusesToShareWhileTheFeatureGateIsClosed() {
        Fixture fixture = new Fixture(templatesDisabled());
        PipelineTemplate template = fixture.addTemplate(OWNER);
        assertThrows(
                PipelineTemplateBindingInvalidException.class,
                () -> fixture.useCase.create(OWNER_PRINCIPAL, OWNER, template.id(), GRANTEE.value(), null, null, NOW));
    }

    @Test
    void theRecipientApprovesAndBothTenantsAuditIt() {
        Fixture fixture = new Fixture(enabled());
        PipelineTemplate template = fixture.addTemplate(OWNER);
        PipelineTemplateShare share =
                fixture.useCase.create(OWNER_PRINCIPAL, OWNER, template.id(), GRANTEE.value(), null, null, NOW);
        PipelineTemplateShare approved =
                fixture.useCase.approve(GRANTEE_PRINCIPAL, GRANTEE, share.id(), NOW.plusSeconds(1));
        assertTrue(approved.approved());
        assertEquals(
                2,
                fixture.audit.actions().stream()
                        .filter("pipeline.template.approve"::equals)
                        .count());
        PipelineTemplateShare again =
                fixture.useCase.approve(GRANTEE_PRINCIPAL, GRANTEE, share.id(), NOW.plusSeconds(2));
        assertTrue(again.approved());
        assertEquals(
                2,
                fixture.audit.actions().stream()
                        .filter("pipeline.template.approve"::equals)
                        .count());
    }

    @Test
    void eitherSideRevokesAndBothTenantsAuditIt() {
        Fixture fixture = new Fixture(enabled());
        PipelineTemplate template = fixture.addTemplate(OWNER);
        PipelineTemplateShare share =
                fixture.useCase.create(OWNER_PRINCIPAL, OWNER, template.id(), GRANTEE.value(), null, null, NOW);
        fixture.useCase.approve(GRANTEE_PRINCIPAL, GRANTEE, share.id(), NOW);
        PipelineTemplateShare revoked =
                fixture.useCase.revoke(GRANTEE_PRINCIPAL, GRANTEE, share.id(), NOW.plusSeconds(1));
        assertFalse(revoked.enabled());
        assertEquals(
                2,
                fixture.audit.actions().stream()
                        .filter("pipeline.template.revoke"::equals)
                        .count());
        PipelineTemplateShare again = fixture.useCase.revoke(OWNER_PRINCIPAL, OWNER, share.id(), NOW.plusSeconds(2));
        assertFalse(again.enabled());
        assertEquals(
                2,
                fixture.audit.actions().stream()
                        .filter("pipeline.template.revoke"::equals)
                        .count());
    }

    @Test
    void instantiationBindsEveryPlaceholderAndAuditsBothTenants() {
        Fixture fixture = new Fixture(enabled());
        PipelineTemplate template = fixture.addTemplate(OWNER);
        PipelineTemplateShare share = fixture.useCase.create(
                OWNER_PRINCIPAL,
                OWNER,
                template.id(),
                GRANTEE.value(),
                Set.of(Scope.READ, Scope.INSTANTIATE),
                null,
                NOW);
        fixture.useCase.approve(GRANTEE_PRINCIPAL, GRANTEE, share.id(), NOW);
        UUID build = UUID.randomUUID();
        UUID channel = UUID.randomUUID();
        fixture.own(GRANTEE, ResourceType.BUILD_CONFIG, build);
        fixture.own(GRANTEE, ResourceType.CHANNEL, channel);
        PipelineDefinition created = fixture.useCase.instantiate(
                GRANTEE_PRINCIPAL,
                GRANTEE,
                share.id(),
                "copy",
                null,
                List.of(
                        new Binding(
                                PipelineTemplatePortability.resource("build", "buildConfigId"),
                                ResourceType.BUILD_CONFIG,
                                build),
                        new Binding(
                                PipelineTemplatePortability.resource("notify", "channelId"),
                                ResourceType.CHANNEL,
                                channel)),
                NOW.plusSeconds(1));
        assertNotNull(created);
        assertEquals(1, fixture.drafts.size());
        PipelineDraft.Stage boundBuild = fixture.drafts.getFirst().stages().getFirst();
        assertEquals(build, boundBuild.config().buildConfigId());
        assertEquals(channel, fixture.drafts.getFirst().stages().get(1).config().channelId());
        assertEquals(
                2,
                fixture.audit.actions().stream()
                        .filter("pipeline.template.share"::equals)
                        .count());
    }

    @Test
    void instantiationRejectsMissingUnknownAndForeignBindings() {
        Fixture fixture = new Fixture(enabled());
        PipelineTemplate template = fixture.addTemplate(OWNER);
        PipelineTemplateShare share = fixture.useCase.create(
                OWNER_PRINCIPAL,
                OWNER,
                template.id(),
                GRANTEE.value(),
                Set.of(Scope.READ, Scope.INSTANTIATE),
                null,
                NOW);
        fixture.useCase.approve(GRANTEE_PRINCIPAL, GRANTEE, share.id(), NOW);
        UUID build = UUID.randomUUID();
        UUID channel = UUID.randomUUID();
        fixture.own(GRANTEE, ResourceType.BUILD_CONFIG, build);
        fixture.own(GRANTEE, ResourceType.CHANNEL, channel);
        assertThrows(
                PipelineTemplateBindingInvalidException.class,
                () -> fixture.useCase.instantiate(
                        GRANTEE_PRINCIPAL,
                        GRANTEE,
                        share.id(),
                        "copy",
                        null,
                        List.of(new Binding(
                                PipelineTemplatePortability.resource("build", "buildConfigId"),
                                ResourceType.BUILD_CONFIG,
                                build)),
                        NOW.plusSeconds(1)));
        assertThrows(
                PipelineTemplateBindingInvalidException.class,
                () -> fixture.useCase.instantiate(
                        GRANTEE_PRINCIPAL,
                        GRANTEE,
                        share.id(),
                        "copy",
                        null,
                        List.of(
                                new Binding(
                                        PipelineTemplatePortability.resource("build", "buildConfigId"),
                                        ResourceType.BUILD_CONFIG,
                                        build),
                                new Binding(
                                        PipelineTemplatePortability.resource("notify", "channelId"),
                                        ResourceType.CHANNEL,
                                        UUID.randomUUID())),
                        NOW.plusSeconds(1)));
        assertThrows(
                PipelineTemplateBindingInvalidException.class,
                () -> fixture.useCase.instantiate(
                        GRANTEE_PRINCIPAL,
                        GRANTEE,
                        share.id(),
                        "copy",
                        null,
                        List.of(
                                new Binding(
                                        PipelineTemplatePortability.resource("build", "buildConfigId"),
                                        ResourceType.BUILD_CONFIG,
                                        build),
                                new Binding(
                                        PipelineTemplatePortability.resource("notify", "channelId"),
                                        ResourceType.CHANNEL,
                                        channel),
                                new Binding("{{resource:extra}}", ResourceType.SCRIPT, UUID.randomUUID())),
                        NOW.plusSeconds(1)));
    }

    @Test
    void anUnapprovedShareHasNoPortableViewAndReadOnlySharesCannotInstantiate() {
        Fixture fixture = new Fixture(enabled());
        PipelineTemplate template = fixture.addTemplate(OWNER);
        PipelineTemplateShare share =
                fixture.useCase.create(OWNER_PRINCIPAL, OWNER, template.id(), GRANTEE.value(), null, null, NOW);
        assertThrows(
                PipelineTemplateBindingInvalidException.class,
                () -> fixture.useCase.portable(GRANTEE_PRINCIPAL, GRANTEE, share.id(), NOW));
        fixture.useCase.approve(GRANTEE_PRINCIPAL, GRANTEE, share.id(), NOW);
        assertNotNull(fixture.useCase.portable(GRANTEE_PRINCIPAL, GRANTEE, share.id(), NOW));
        assertThrows(
                PipelineTemplateBindingInvalidException.class,
                () -> fixture.useCase.instantiate(
                        GRANTEE_PRINCIPAL, GRANTEE, share.id(), "copy", null, List.of(), NOW));
    }

    @Test
    void templateIdInstantiationUsesTheApprovedShareAndAppliesParameterDefaults() {
        Fixture fixture = new Fixture(enabled());
        PipelineTemplate template = template(OWNER);
        template = new PipelineTemplate(
                template.id(),
                template.tenantId(),
                template.name(),
                template.description(),
                template.templateVersion(),
                template.stages(),
                template.createdBy(),
                template.updatedBy(),
                template.createdAt(),
                template.updatedAt(),
                template.deletedAt(),
                new PipelineDefinitionOptions(
                        2,
                        8,
                        100,
                        PipelineFailurePolicy.STOP_PIPELINE,
                        86400,
                        List.of(new com.lightningpom.core.pipeline.PipelineParameter(
                                "env",
                                com.lightningpom.core.pipeline.PipelineParameter.Type.STRING,
                                true,
                                null,
                                List.of("staging", "prod"),
                                "",
                                false)),
                        null));
        fixture.addTemplate(OWNER);
        fixture.templates.rows.put(template.id(), template);
        PipelineTemplateShare share = fixture.useCase.create(
                OWNER_PRINCIPAL,
                OWNER,
                template.id(),
                GRANTEE.value(),
                Set.of(Scope.READ, Scope.INSTANTIATE),
                null,
                NOW);
        fixture.useCase.approve(GRANTEE_PRINCIPAL, GRANTEE, share.id(), NOW);
        UUID build = UUID.randomUUID();
        UUID channel = UUID.randomUUID();
        fixture.own(GRANTEE, ResourceType.BUILD_CONFIG, build);
        fixture.own(GRANTEE, ResourceType.CHANNEL, channel);

        PipelineDefinition created = fixture.useCase.instantiateForTemplate(
                GRANTEE_PRINCIPAL,
                GRANTEE,
                template.id(),
                "copy",
                null,
                true,
                List.of(
                        new Binding(
                                PipelineTemplatePortability.resource("build", "buildConfigId"),
                                ResourceType.BUILD_CONFIG,
                                build),
                        new Binding(
                                PipelineTemplatePortability.resource("notify", "channelId"),
                                ResourceType.CHANNEL,
                                channel)),
                Map.of("env", "prod"),
                NOW.plusSeconds(1));

        assertNotNull(created);
        assertEquals(
                "prod",
                fixture.drafts.getFirst().options().parameters().getFirst().defaultValue());
        assertEquals(
                build, fixture.drafts.getFirst().stages().getFirst().config().buildConfigId());
    }

    @Test
    void approvedSharesAppearInTheRecipientLibraryWithoutOwnerMetadata() {
        Fixture fixture = new Fixture(enabled());
        PipelineTemplate template = fixture.addTemplate(OWNER);
        PipelineTemplateShare share = fixture.useCase.create(
                OWNER_PRINCIPAL, OWNER, template.id(), GRANTEE.value(), Set.of(Scope.READ), null, NOW);
        fixture.useCase.approve(GRANTEE_PRINCIPAL, GRANTEE, share.id(), NOW);

        var visible = fixture.useCase.visibleTemplates(GRANTEE_PRINCIPAL, GRANTEE, null, NOW.plusSeconds(1));

        assertEquals(1, visible.size());
        assertEquals(share.id(), visible.getFirst().shareId());
        assertEquals(template.id(), visible.getFirst().template().id());
        assertEquals(
                PipelineTemplatePortability.resource("build", "buildConfigId"),
                visible.getFirst().portable().stages().getFirst().config().buildConfigId());
    }

    @Test
    void listFiltersByStateAndCutsThePage() {
        Fixture fixture = new Fixture(enabled());
        PipelineTemplate first = fixture.addTemplate(OWNER);
        PipelineTemplate second = fixture.addTemplate(OWNER);
        PipelineTemplateShare pending =
                fixture.useCase.create(OWNER_PRINCIPAL, OWNER, first.id(), GRANTEE.value(), null, null, NOW);
        PipelineTemplateShare approved = fixture.useCase.create(
                OWNER_PRINCIPAL, OWNER, second.id(), GRANTEE.value(), null, null, NOW.plusSeconds(1));
        fixture.useCase.approve(GRANTEE_PRINCIPAL, GRANTEE, approved.id(), NOW.plusSeconds(2));
        var page = fixture.useCase.list(
                OWNER_PRINCIPAL, OWNER, Direction.OUTBOUND, State.PENDING, PageRequest.of(1, 10), NOW.plusSeconds(3));
        assertEquals(1, page.total());
        assertEquals(pending.id(), page.records().getFirst().id());
        var approvedPage = fixture.useCase.list(
                GRANTEE_PRINCIPAL,
                GRANTEE,
                Direction.INBOUND,
                State.APPROVED,
                PageRequest.of(1, 10),
                NOW.plusSeconds(3));
        assertEquals(1, approvedPage.total());
        assertEquals(approved.id(), approvedPage.records().getFirst().id());
        var all = fixture.useCase.list(
                OWNER_PRINCIPAL, OWNER, Direction.OUTBOUND, null, PageRequest.of(2, 1), NOW.plusSeconds(3));
        assertEquals(2, all.total());
        assertEquals(1, all.records().size());
    }

    private static final class Fixture {
        private final Shares shares = new Shares();
        private final Templates templates = new Templates();
        private final Tenants tenants = new Tenants();
        private final Catalog catalog = new Catalog();
        private final RecordingAudit audit = new RecordingAudit();
        private final List<PipelineDraft> drafts = new ArrayList<>();
        private final ManagePipelineTemplateSharesUseCase useCase;

        Fixture(PipelineFeatures features) {
            tenants.known.add(OWNER.value());
            tenants.known.add(GRANTEE.value());
            this.useCase = new ManagePipelineTemplateSharesUseCase(
                    shares.proxy,
                    templates.proxy,
                    tenants.proxy,
                    catalog,
                    this::createFromTemplate,
                    features,
                    audit,
                    NoTransactionUnitOfWork.INSTANCE);
        }

        PipelineTemplate addTemplate(TenantId tenant) {
            PipelineTemplate template = template(tenant);
            templates.rows.put(template.id(), template);
            return template;
        }

        void own(TenantId tenant, ResourceType type, UUID id) {
            catalog.owned.add(tenant.value() + ":" + type + ":" + id);
        }

        private PipelineDefinition createFromTemplate(
                Principal caller, TenantId tenant, PipelineDraft draft, Instant now) {
            drafts.add(draft);
            return new PipelineDefinition(
                    UUID.randomUUID(),
                    tenant.value(),
                    draft.name(),
                    draft.description(),
                    true,
                    1,
                    1,
                    caller.id(),
                    now,
                    caller.id(),
                    now,
                    null,
                    List.of(),
                    draft.options());
        }
    }

    private static final class Shares implements InvocationHandler {
        private final Map<UUID, PipelineTemplateShare> rows = new HashMap<>();
        private final PipelineTemplateShareStore proxy = proxy(PipelineTemplateShareStore.class, this);

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "create" -> {
                    PipelineTemplateShare share = (PipelineTemplateShare) args[0];
                    rows.put(share.id(), share);
                    yield share;
                }
                case "findAcrossSides" ->
                    Optional.ofNullable(rows.get((UUID) args[1]))
                            .filter(row -> row.tenantId().equals(args[0])
                                    || row.granteeTenantId().equals(args[0]));
                case "findReceived" ->
                    Optional.ofNullable(rows.get((UUID) args[1]))
                            .filter(row -> row.granteeTenantId().equals(args[0]));
                case "findByPair" ->
                    rows.values().stream()
                            .filter(row -> row.tenantId().equals(args[0])
                                    && row.templateId().equals(args[1])
                                    && row.granteeTenantId().equals(args[2]))
                            .findFirst();
                case "findVisibleForGrantee" ->
                    rows.values().stream()
                            .filter(row -> row.granteeTenantId().equals(args[0])
                                    && row.templateId().equals(args[1])
                                    && row.visibleAt((Instant) args[2]))
                            .findFirst();
                case "shares" ->
                    rows.values().stream()
                            .filter(row -> args[1] == Direction.INBOUND
                                    ? row.granteeTenantId().equals(args[0])
                                    : row.tenantId().equals(args[0]))
                            .sorted((left, right) -> right.createdAt().compareTo(left.createdAt()))
                            .toList();
                case "countForTemplate" ->
                    (int) rows.values().stream()
                            .filter(row -> row.tenantId().equals(args[0])
                                    && row.templateId().equals(args[1]))
                            .count();
                case "approve" -> {
                    PipelineTemplateShare row = rows.get((UUID) args[1]);
                    if (row == null
                            || row.approved()
                            || !row.enabled()
                            || !row.granteeTenantId().equals(args[0])) {
                        yield false;
                    }
                    rows.put(
                            row.id(),
                            new PipelineTemplateShare(
                                    row.id(),
                                    row.tenantId(),
                                    row.templateId(),
                                    row.granteeTenantId(),
                                    row.scopes(),
                                    true,
                                    row.expiresAt(),
                                    row.createdBy(),
                                    (String) args[2],
                                    row.createdAt(),
                                    (Instant) args[3]));
                    yield true;
                }
                case "revoke" -> {
                    PipelineTemplateShare row = rows.get((UUID) args[1]);
                    if (row == null
                            || !row.enabled()
                            || (!row.tenantId().equals(args[0])
                                    && !row.granteeTenantId().equals(args[0]))) {
                        yield false;
                    }
                    rows.put(
                            row.id(),
                            new PipelineTemplateShare(
                                    row.id(),
                                    row.tenantId(),
                                    row.templateId(),
                                    row.granteeTenantId(),
                                    row.scopes(),
                                    false,
                                    row.expiresAt(),
                                    row.createdBy(),
                                    row.approvedBy(),
                                    row.createdAt(),
                                    (Instant) args[2]));
                    yield true;
                }
                default -> throw new UnsupportedOperationException(method.getName());
            };
        }
    }

    private static final class Templates implements InvocationHandler {
        private final Map<UUID, PipelineTemplate> rows = new HashMap<>();
        private final PipelineTemplateStore proxy = proxy(PipelineTemplateStore.class, this);

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.getName().equals("find")) {
                return Optional.ofNullable(rows.get((UUID) args[1]))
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

    private static final class Catalog
            implements com.lightningpom.pipeline.core.pipeline.PipelineTemplateBindingCatalog {
        private final Set<String> owned = new HashSet<>();

        @Override
        public boolean exists(TenantId tenant, PipelineTemplatePortability.ResourceType resourceType, UUID resourceId) {
            return owned.contains(tenant.value() + ":" + resourceType + ":" + resourceId);
        }
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
