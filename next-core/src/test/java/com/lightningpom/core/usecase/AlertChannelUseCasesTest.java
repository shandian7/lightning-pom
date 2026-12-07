package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelNotFoundException;
import com.lightningpom.core.alert.AlertChannelProvider;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.alert.AlertChannelTakenException;
import com.lightningpom.core.alert.AlertDelivery;
import com.lightningpom.core.alert.AlertDeliveryStore;
import com.lightningpom.core.alert.AlertRule;
import com.lightningpom.core.alert.AlertRuleStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AlertChannelUseCasesTest {

    private static final Instant AT = Instant.parse("2026-11-16T10:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Principal OWNER =
            new Principal("00000000-0000-0000-0000-00000000a001", TENANT, Set.of(Role.OWNER));

    private final Channels channels = new Channels();
    private final Cipher cipher = new Cipher();
    private final Audit audit = new Audit();
    private final Sender sender = new Sender();

    @Test
    void createSealsTheConfigAndAuditsTheNonSecretPart() {
        AlertChannel created = create().create(OWNER, TENANT, "  ops  ", webhook("hooks.example.com"), true, AT);

        assertEquals("ops", created.name());
        assertEquals("sealed:hooks.example.com|", created.config().ciphertext());
        assertEquals(AlertChannelProvider.GENERIC, created.provider());
        assertEquals("hooks.example.com", created.endpointHint());
        assertTrue(created.enabled());
        assertEquals(1, channels.rows.size());
        assertEquals("alert.channel.create", audit.events.getFirst().action());
        assertEquals("alert-channel/" + created.id(), audit.events.getFirst().target());
        assertFalse(audit.events.getFirst().detail().contains("signing"), "the secret never enters the chain");
    }

    @Test
    void aDuplicateNameIsTheStoresRefusalAndNotAReadThenWrite() {
        create().create(OWNER, TENANT, "ops", webhook("hooks.example.com"), true, AT);

        assertThrows(
                AlertChannelTakenException.class,
                () -> create().create(OWNER, TENANT, "ops", webhook("hooks2.example.com"), true, AT));
    }

    @Test
    void updateKeepsTheCreationRowAndReplacesTheConfig() {
        AlertChannel created = create().create(OWNER, TENANT, "ops", webhook("hooks.example.com"), true, AT);

        AlertChannel updated = update().update(
                        OWNER, TENANT, created.id(), "ops-2", webhook("hooks2.example.com"), false, AT.plusSeconds(5));

        assertEquals(created.id(), updated.id());
        assertEquals(created.createdBy(), updated.createdBy());
        assertEquals(created.createdAt(), updated.createdAt());
        assertEquals("ops-2", updated.name());
        assertFalse(updated.enabled());
        assertEquals("sealed:hooks2.example.com|", updated.config().ciphertext());
        assertEquals("alert.channel.update", audit.events.getLast().action());
    }

    @Test
    void listAndDeleteStayInsideTheTenant() {
        AlertChannel created = create().create(OWNER, TENANT, "ops", webhook("hooks.example.com"), true, AT);

        PageResult<AlertChannel> page =
                new ListAlertChannelsUseCase(channels).page(OWNER, TENANT, null, PageRequest.of(1, 20));
        assertEquals(1, page.total());
        assertEquals(created.id(), page.records().getFirst().id());

        TenantId otherTenant = new TenantId(UUID.randomUUID());
        Principal otherOwner = new Principal("00000000-0000-0000-0000-00000000a003", otherTenant, Set.of(Role.OWNER));
        assertThrows(
                AlertChannelNotFoundException.class, () -> delete().delete(otherOwner, otherTenant, created.id(), AT));
        delete().delete(OWNER, TENANT, created.id(), AT);
        assertTrue(channels.rows.isEmpty());
        assertEquals("alert.channel.delete", audit.events.getLast().action());
    }

    @Test
    void testSendsOneFixedMessageAndRecordsTheVerdict() {
        AlertChannel created = create().create(OWNER, TENANT, "ops", webhook("hooks.example.com"), true, AT);

        AlertChannelSender.Delivery delivery = test().test(OWNER, TENANT, created.id(), AT);

        assertTrue(delivery.sent());
        assertEquals(TestAlertChannelUseCase.SUBJECT, sender.subject);
        assertEquals(TestAlertChannelUseCase.BODY, sender.body);
        assertEquals("alert.channel.test", audit.events.getLast().action());
        assertTrue(audit.events.getLast().detail().contains("result=sent"));
    }

    @Test
    void aNonOwnerCannotManageChannels() {
        Principal observer = new Principal("00000000-0000-0000-0000-00000000a002", TENANT, Set.of(Role.OBSERVER));

        assertThrows(
                AuthorizationException.class,
                () -> create().create(observer, TENANT, "ops", webhook("hooks.example.com"), true, AT));
    }

    private CreateAlertChannelUseCase create() {
        return new CreateAlertChannelUseCase(channels, cipher, audit, NoTransactionUnitOfWork.INSTANCE);
    }

    private UpdateAlertChannelUseCase update() {
        return new UpdateAlertChannelUseCase(channels, cipher, audit, NoTransactionUnitOfWork.INSTANCE);
    }

    private DeleteAlertChannelUseCase delete() {
        return new DeleteAlertChannelUseCase(channels, new NoRules(), audit, NoTransactionUnitOfWork.INSTANCE);
    }

    private TestAlertChannelUseCase test() {
        return new TestAlertChannelUseCase(
                channels, cipher, sender, new NoDeliveries(), audit, NoTransactionUnitOfWork.INSTANCE);
    }

    private static AlertChannelConfig webhook(String host) {
        return new AlertChannelConfig.Webhook(
                "https://" + host + "/hook", AlertChannelProvider.GENERIC, "signing-secret", 5_000);
    }

    private static final class Channels implements AlertChannelStore {

        private final Map<UUID, AlertChannel> rows = new LinkedHashMap<>();

        @Override
        public PageResult<AlertChannel> page(TenantId tenant, String query, PageRequest request) {
            List<AlertChannel> visible = rows.values().stream()
                    .filter(channel -> channel.tenant().equals(tenant))
                    .toList();
            return PageResult.of(visible, visible.size(), request);
        }

        @Override
        public Optional<AlertChannel> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id))
                    .filter(channel -> channel.tenant().equals(tenant));
        }

        @Override
        public void create(AlertChannel channel) {
            if (rows.values().stream()
                    .anyMatch(row ->
                            row.tenant().equals(channel.tenant()) && row.name().equals(channel.name()))) {
                throw new AlertChannelTakenException("name taken");
            }
            rows.put(channel.id(), channel);
        }

        @Override
        public void update(AlertChannel channel) {
            rows.put(channel.id(), channel);
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            AlertChannel removed = rows.get(id);
            if (removed == null || !removed.tenant().equals(tenant)) {
                return false;
            }
            rows.remove(id);
            return true;
        }
    }

    private static final class Cipher implements AlertChannelCipher {

        @Override
        public SealedSecret seal(AlertChannelConfig config) {
            return new SealedSecret("sealed:" + config.endpointHint() + "|", 1);
        }

        @Override
        public AlertChannelConfig open(SealedSecret sealed) {
            return webhook("hooks.example.com");
        }
    }

    private static final class NoDeliveries implements AlertDeliveryStore {

        @Override
        public void create(AlertDelivery delivery) {}

        @Override
        public List<AlertDelivery> due(TenantId tenant, Instant now, int limit) {
            return List.of();
        }

        @Override
        public Optional<AlertDelivery> find(TenantId tenant, UUID id) {
            return Optional.empty();
        }

        @Override
        public void update(AlertDelivery delivery) {}

        @Override
        public PageResult<AlertDelivery> page(TenantId tenant, PageRequest request) {
            return PageResult.empty(request);
        }

        @Override
        public Summary summary(TenantId tenant) {
            return new Summary(0, 0, 0, 0);
        }
    }

    private static final class NoRules implements AlertRuleStore {

        @Override
        public PageResult<AlertRule> page(TenantId tenant, PageRequest request) {
            return PageResult.empty(request);
        }

        @Override
        public List<AlertRule> listEnabled(TenantId tenant) {
            return List.of();
        }

        @Override
        public Optional<AlertRule> find(TenantId tenant, UUID id) {
            return Optional.empty();
        }

        @Override
        public void create(AlertRule rule) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void update(AlertRule rule) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return false;
        }

        @Override
        public boolean referencedByRules(TenantId tenant, UUID channelId) {
            return false;
        }

        @Override
        public void silence(TenantId tenant, UUID id, Instant silentUntil, String updatedBy, Instant now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Summary summary(TenantId tenant) {
            return new Summary(0, 0, 0, 0, 0);
        }
    }

    private static final class Sender implements AlertChannelSender {

        private String subject;
        private String body;

        @Override
        public Delivery send(
                AlertChannel channel, AlertChannelConfig config, String subject, String body, Instant now) {
            this.subject = subject;
            this.body = body;
            return new Delivery(true, "HTTP 200");
        }
    }

    private static final class Audit implements AuditRecorder {

        private final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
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
}
