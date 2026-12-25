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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelNotFoundException;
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

/** Replaces a channel's name, config and enabled flag; the identity and creation row do not move. */
public final class UpdateAlertChannelUseCase {

    public static final Action ACTION = Action.MANAGE_ALERT_CHANNELS;

    public static final String VERB = "alert.channel.update";

    private final AlertChannelStore channels;
    private final AlertChannelCipher cipher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public UpdateAlertChannelUseCase(
            AlertChannelStore channels, AlertChannelCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.channels = channels;
        this.cipher = cipher;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public AlertChannel update(
            Principal caller,
            TenantId tenant,
            UUID id,
            String name,
            AlertChannelConfig config,
            boolean enabled,
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        AlertChannel existing =
                channels.find(tenant, id).orElseThrow(() -> new AlertChannelNotFoundException("no such channel"));
        AlertChannel updated = new AlertChannel(
                existing.id(),
                existing.tenant(),
                AlertChannelNames.require(name),
                config.kind(),
                config instanceof AlertChannelConfig.Webhook webhook ? webhook.provider() : null,
                config.endpointHint(),
                cipher.seal(config),
                enabled,
                existing.createdBy(),
                existing.createdAt(),
                caller.id(),
                now);
        String detail =
                AuditDetails.of("name", updated.name(), "kind", config.kind().name(), "host", config.endpointHint());
        unitOfWork.run(() -> {
            channels.update(updated);
            audit.append(
                    AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.ALERT_CHANNEL + updated.id(), detail, now));
            return null;
        });
        return updated;
    }
}
