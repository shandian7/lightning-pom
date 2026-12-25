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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelKind;
import com.lightningpom.core.alert.AlertChannelProvider;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.alert.AlertRuleTakenException;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.observability.core.alert.AlertRule;
import com.lightningpom.observability.core.alert.AlertRuleOwners;
import com.lightningpom.observability.core.alert.AlertRuleParams;
import com.lightningpom.observability.core.alert.AlertRuleStore;
import com.lightningpom.observability.core.alert.AlertSeverity;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AlertRuleUseCasesTest {

    private static final Instant AT = Instant.parse("2026-11-16T14:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final UUID USER = UUID.fromString("00000000-0000-0000-0000-00000000b001");
    private static final UUID CHANNEL = UUID.fromString("00000000-0000-0000-0000-00000000b002");
    private static final Principal OWNER =
            new Principal("00000000-0000-0000-0000-00000000b003", TENANT, Set.of(Role.OWNER));

    private final Rules rules = new Rules();
    private final Channels channels = new Channels();
    private final RecordingAudit audit = new RecordingAudit();

    private AlertRuleOwners owners() {
        return new AlertRuleOwners((tenant, ids) -> Set.copyOf(ids), channels);
    }

    @Test
    void createWritesOwnersAndChannelsAndAuditsTheRule() {
        AlertRule rule = create().create(
                        OWNER,
                        TENANT,
                        "  agents  ",
                        AlertSeverity.CRITICAL,
                        true,
                        true,
                        input(new AlertRuleParams.AgentStale(15)),
                        AT);

        assertEquals("agents", rule.name());
        assertEquals(List.of(USER), rule.ownerIds());
        assertEquals(List.of(CHANNEL), rule.channelIds());
        assertEquals(1, rules.rows.size());
        assertEquals("alert.rule.create", audit.events.getFirst().action());
        assertEquals("alert-rule/" + rule.id(), audit.events.getFirst().target());
    }

    @Test
    void anOwnerOutsideTheTenantIsRefusedBeforeAnythingIsWritten() {
        AlertRuleOwners strict = new AlertRuleOwners((tenant, ids) -> Set.of(), channels);

        assertThrows(
                IllegalArgumentException.class,
                () -> new CreateAlertRuleUseCase(rules, strict, audit, NoTransactionUnitOfWork.INSTANCE)
                        .create(
                                OWNER,
                                TENANT,
                                "agents",
                                AlertSeverity.WARNING,
                                true,
                                true,
                                input(new AlertRuleParams.AgentStale(15)),
                                AT));
        assertTrue(rules.rows.isEmpty());
    }

    @Test
    void aDisabledOrMissingChannelIsRefused() {
        channels.enabled = false;

        assertThrows(
                IllegalArgumentException.class,
                () -> create().create(
                                OWNER,
                                TENANT,
                                "agents",
                                AlertSeverity.WARNING,
                                true,
                                true,
                                input(new AlertRuleParams.AgentStale(15)),
                                AT));
    }

    @Test
    void updateReplacesTheValuesAndKeepsTheSilenceStamp() {
        AlertRule created = create().create(
                        OWNER,
                        TENANT,
                        "agents",
                        AlertSeverity.WARNING,
                        true,
                        true,
                        input(new AlertRuleParams.AgentStale(15)),
                        AT);
        rules.silence(TENANT, created.id(), AT.plusSeconds(600), OWNER.id(), AT.plusSeconds(1));

        AlertRule updated = update().update(
                        OWNER,
                        TENANT,
                        created.id(),
                        "builds",
                        AlertSeverity.INFO,
                        false,
                        false,
                        input(new AlertRuleParams.BuildFailed(60, 3)),
                        AT.plusSeconds(2));

        assertEquals("builds", updated.name());
        assertEquals(AlertRuleParams.BuildFailed.class, updated.params().getClass());
        assertEquals(AT.plusSeconds(600), updated.silentUntil());
        assertEquals("alert.rule.update", audit.events.getLast().action());
    }

    @Test
    void aDisabledRuleCannotBeSilencedButAnOldStampCanStillBeCleared() {
        AlertRule created = create().create(
                        OWNER,
                        TENANT,
                        "agents",
                        AlertSeverity.WARNING,
                        false,
                        true,
                        input(new AlertRuleParams.AgentStale(15)),
                        AT);

        assertThrows(
                IllegalArgumentException.class,
                () -> silence().silence(OWNER, TENANT, created.id(), AT.plusSeconds(600), AT));
        assertNull(silence().silence(OWNER, TENANT, created.id(), null, AT).silentUntil());
    }

    @Test
    void silenceCanBeSetAndClearedButNotBackdated() {
        AlertRule created = create().create(
                        OWNER,
                        TENANT,
                        "agents",
                        AlertSeverity.WARNING,
                        true,
                        true,
                        input(new AlertRuleParams.AgentStale(15)),
                        AT);

        AlertRule silenced = silence().silence(OWNER, TENANT, created.id(), AT.plusSeconds(600), AT);
        assertEquals(AT.plusSeconds(600), silenced.silentUntil());
        assertEquals("alert.rule.silence", audit.events.getLast().action());

        AlertRule cleared = silence().silence(OWNER, TENANT, created.id(), null, AT.plusSeconds(1));
        assertNull(cleared.silentUntil());

        assertThrows(
                IllegalArgumentException.class,
                () -> silence().silence(OWNER, TENANT, created.id(), AT, AT.plusSeconds(2)));
    }

    @Test
    void anObserverCannotWriteAndADuplicateNameIsTheStoresRefusal() {
        Principal observer = new Principal("00000000-0000-0000-0000-00000000b004", TENANT, Set.of(Role.OBSERVER));
        assertThrows(
                AuthorizationException.class,
                () -> create().create(
                                observer,
                                TENANT,
                                "agents",
                                AlertSeverity.WARNING,
                                true,
                                true,
                                input(new AlertRuleParams.AgentStale(15)),
                                AT));

        create().create(
                        OWNER,
                        TENANT,
                        "agents",
                        AlertSeverity.WARNING,
                        true,
                        true,
                        input(new AlertRuleParams.AgentStale(15)),
                        AT);
        assertThrows(
                AlertRuleTakenException.class,
                () -> create().create(
                                OWNER,
                                TENANT,
                                "agents",
                                AlertSeverity.WARNING,
                                true,
                                true,
                                input(new AlertRuleParams.AgentStale(15)),
                                AT));
    }

    @Test
    void listAndDeleteStayInsideTheTenant() {
        AlertRule created = create().create(
                        OWNER,
                        TENANT,
                        "agents",
                        AlertSeverity.WARNING,
                        true,
                        true,
                        input(new AlertRuleParams.AgentStale(15)),
                        AT);

        assertEquals(
                1,
                new ListAlertRulesUseCase(rules)
                        .page(OWNER, TENANT, PageRequest.of(1, 20))
                        .total());
        delete().delete(OWNER, TENANT, created.id(), AT);
        assertTrue(rules.rows.isEmpty());
        assertEquals("alert.rule.delete", audit.events.getLast().action());
    }

    private CreateAlertRuleUseCase create() {
        return new CreateAlertRuleUseCase(rules, owners(), audit, NoTransactionUnitOfWork.INSTANCE);
    }

    private UpdateAlertRuleUseCase update() {
        return new UpdateAlertRuleUseCase(rules, owners(), audit, NoTransactionUnitOfWork.INSTANCE);
    }

    private DeleteAlertRuleUseCase delete() {
        return new DeleteAlertRuleUseCase(rules, audit, NoTransactionUnitOfWork.INSTANCE);
    }

    private SilenceAlertRuleUseCase silence() {
        return new SilenceAlertRuleUseCase(rules, audit, NoTransactionUnitOfWork.INSTANCE);
    }

    private static AlertRuleOwners.Values input(AlertRuleParams params) {
        return new AlertRuleOwners.Values(params, 60, 2, List.of(USER), List.of(CHANNEL));
    }

    private static final class Rules implements AlertRuleStore {

        private final Map<UUID, AlertRule> rows = new LinkedHashMap<>();

        @Override
        public PageResult<AlertRule> page(TenantId tenant, PageRequest request) {
            List<AlertRule> visible = rows.values().stream()
                    .filter(rule -> rule.tenant().equals(tenant))
                    .toList();
            return PageResult.of(visible, visible.size(), request);
        }

        @Override
        public List<AlertRule> listEnabled(TenantId tenant) {
            return rows.values().stream()
                    .filter(rule -> rule.tenant().equals(tenant) && rule.enabled())
                    .toList();
        }

        @Override
        public Summary summary(TenantId tenant) {
            List<AlertRule> visible = rows.values().stream()
                    .filter(rule -> rule.tenant().equals(tenant))
                    .toList();
            return new Summary(
                    visible.size(),
                    (int) visible.stream().filter(AlertRule::enabled).count(),
                    (int) visible.stream()
                            .filter(rule -> rule.severity() == AlertSeverity.CRITICAL)
                            .count(),
                    (int) visible.stream()
                            .filter(rule -> rule.severity() == AlertSeverity.WARNING)
                            .count(),
                    (int) visible.stream()
                            .filter(rule -> rule.severity() == AlertSeverity.INFO)
                            .count());
        }

        @Override
        public Optional<AlertRule> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id))
                    .filter(rule -> rule.tenant().equals(tenant));
        }

        @Override
        public void create(AlertRule rule) {
            if (rows.values().stream()
                    .anyMatch(row ->
                            row.tenant().equals(rule.tenant()) && row.name().equals(rule.name()))) {
                throw new AlertRuleTakenException("name taken");
            }
            rows.put(rule.id(), rule);
        }

        @Override
        public void update(AlertRule rule) {
            rows.put(rule.id(), rule);
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return rows.remove(id) != null;
        }

        @Override
        public boolean referencedByRules(TenantId tenant, UUID channelId) {
            return rows.values().stream().anyMatch(rule -> rule.channelIds().contains(channelId));
        }

        @Override
        public void silence(TenantId tenant, UUID id, Instant silentUntil, String updatedBy, Instant now) {
            AlertRule rule = rows.get(id);
            if (rule == null) {
                return;
            }
            rows.put(
                    id,
                    new AlertRule(
                            rule.id(),
                            rule.tenant(),
                            rule.name(),
                            rule.type(),
                            rule.severity(),
                            rule.enabled(),
                            rule.params(),
                            rule.repeatMinutes(),
                            rule.resolveAfterClean(),
                            rule.notifyOnResolve(),
                            silentUntil,
                            rule.ownerIds(),
                            rule.channelIds(),
                            rule.createdBy(),
                            rule.createdAt(),
                            updatedBy,
                            now));
        }
    }

    private static final class Channels implements AlertChannelStore {

        private final Map<UUID, List<AlertChannel>> rows = new LinkedHashMap<>();
        private boolean enabled = true;

        Channels() {
            rows.put(
                    CHANNEL,
                    List.of(new AlertChannel(
                            CHANNEL,
                            TENANT,
                            "ops",
                            AlertChannelKind.WEBHOOK,
                            AlertChannelProvider.GENERIC,
                            "hooks.example.com",
                            new SealedSecret("sealed", 1),
                            true,
                            "operator",
                            AT,
                            "operator",
                            AT)));
        }

        @Override
        public PageResult<AlertChannel> page(TenantId tenant, String query, PageRequest request) {
            return PageResult.of(List.of(), 0, request);
        }

        @Override
        public Optional<AlertChannel> find(TenantId tenant, UUID id) {
            return rows.getOrDefault(id, List.of()).stream()
                    .filter(channel -> channel.tenant().equals(tenant) && channel.enabled() == enabled)
                    .findFirst();
        }

        @Override
        public void create(AlertChannel channel) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void update(AlertChannel channel) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return false;
        }
    }
}
