package com.lightningpom.observability.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.UUID;

/**
 * Records one notification channel. Owners only: the row carries a credential, and the operator who may
 * receive an alert is not necessarily the one who may point the platform at an address.
 */
public final class CreateAlertChannelUseCase {

    public static final Action ACTION = Action.MANAGE_ALERT_CHANNELS;

    public static final String VERB = "alert.channel.create";

    private final AlertChannelStore channels;
    private final AlertChannelCipher cipher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public CreateAlertChannelUseCase(
            AlertChannelStore channels, AlertChannelCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.channels = channels;
        this.cipher = cipher;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public AlertChannel create(
            Principal caller, TenantId tenant, String name, AlertChannelConfig config, boolean enabled, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        String normalized = AlertChannelNames.require(name);
        AlertChannel channel = new AlertChannel(
                UUID.randomUUID(),
                tenant,
                normalized,
                config.kind(),
                config instanceof AlertChannelConfig.Webhook webhook ? webhook.provider() : null,
                config.endpointHint(),
                cipher.seal(config),
                enabled,
                caller.id(),
                now,
                caller.id(),
                now);
        String detail =
                AuditDetails.of("name", normalized, "kind", config.kind().name(), "host", config.endpointHint());
        unitOfWork.run(() -> {
            channels.create(channel);
            audit.append(
                    AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.ALERT_CHANNEL + channel.id(), detail, now));
            return null;
        });
        return channel;
    }
}
