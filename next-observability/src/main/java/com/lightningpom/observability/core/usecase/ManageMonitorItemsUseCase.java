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
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.observability.core.monitor.MonitorCheck;
import com.lightningpom.observability.core.monitor.MonitorItem;
import com.lightningpom.observability.core.monitor.MonitorItemNotFoundException;
import com.lightningpom.observability.core.monitor.MonitorKind;
import com.lightningpom.observability.core.monitor.MonitorNameTakenException;
import com.lightningpom.observability.core.monitor.MonitorNotification;
import com.lightningpom.observability.core.monitor.MonitorStatus;
import com.lightningpom.observability.core.monitor.MonitorStore;
import com.lightningpom.observability.core.monitor.MonitorTargets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The operator-facing half of monitoring: create, edit, enable/disable and delete monitor items, plus the
 * history and notification reads. Reads need {@code READ_ALERTS}, writes need {@code MANAGE_ALERTS} (the same
 * pair the alert rules use), and every write leaves an audit record.
 */
public final class ManageMonitorItemsUseCase {

    public static final Action READ_ACTION = Action.READ_ALERTS;
    public static final Action WRITE_ACTION = Action.MANAGE_ALERTS;
    public static final String CREATE_VERB = "alert.monitor.create";
    public static final String UPDATE_VERB = "alert.monitor.update";
    public static final String DELETE_VERB = "alert.monitor.delete";

    public static final int MAX_CHECKS_READ = 500;
    public static final int MAX_NOTIFICATIONS_READ = 200;

    private final MonitorStore store;
    private final AlertChannelStore channels;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public ManageMonitorItemsUseCase(
            MonitorStore store, AlertChannelStore channels, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.store = store;
        this.channels = channels;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    /** The editable fields of one item, as submitted by the console. */
    public record ItemInput(
            String name,
            MonitorKind kind,
            String target,
            String metric,
            Integer threshold,
            Integer intervalMinutes,
            Integer repeatMinutes,
            Boolean enabled,
            List<UUID> channelIds) {}

    public List<MonitorItem> list(Principal caller, TenantId tenant) {
        RoleBasedAuthorizer.require(caller, READ_ACTION, tenant);
        return store.list(tenant);
    }

    public MonitorItem find(Principal caller, TenantId tenant, UUID id) {
        RoleBasedAuthorizer.require(caller, READ_ACTION, tenant);
        return store.find(tenant, id).orElseThrow(() -> new MonitorItemNotFoundException("监控项不存在：" + id));
    }

    public List<MonitorCheck> checks(
            Principal caller, TenantId tenant, UUID itemId, Long fromEpochMillis, Long toEpochMillis, Integer limit) {
        find(caller, tenant, itemId);
        int bounded = limit == null ? 200 : Math.max(1, Math.min(limit, MAX_CHECKS_READ));
        return store.checks(tenant, itemId, fromEpochMillis, toEpochMillis, bounded);
    }

    public List<MonitorNotification> notifications(Principal caller, TenantId tenant, UUID itemId, Integer limit) {
        find(caller, tenant, itemId);
        int bounded = limit == null ? 50 : Math.max(1, Math.min(limit, MAX_NOTIFICATIONS_READ));
        return store.notifications(tenant, itemId, bounded);
    }

    public MonitorItem create(Principal caller, TenantId tenant, ItemInput input, Instant now) {
        RoleBasedAuthorizer.require(caller, WRITE_ACTION, tenant);
        Validated v = validate(tenant, input, null);
        UUID id = UUID.randomUUID();
        MonitorItem item = new MonitorItem(
                id,
                tenant,
                v.name(),
                new MonitorItem.Config(
                        v.kind(), v.spec().target(), v.spec().metric(), v.spec().threshold()),
                v.intervalMinutes(),
                v.repeatMinutes(),
                v.enabled(),
                new MonitorItem.RunState(MonitorStatus.UNKNOWN, null, null, null, now),
                v.channelIds(),
                caller.id(),
                now,
                caller.id(),
                now);
        String detail = AuditDetails.of("name", v.name(), "kind", v.kind().name(), "result", "created");
        unitOfWork.run(() -> {
            store.create(item);
            audit.append(AuditEvent.of(tenant, caller.id(), CREATE_VERB, "monitor/" + id, detail, now));
            return null;
        });
        return item;
    }

    public MonitorItem update(Principal caller, TenantId tenant, UUID id, ItemInput input, Instant now) {
        RoleBasedAuthorizer.require(caller, WRITE_ACTION, tenant);
        MonitorItem existing =
                store.find(tenant, id).orElseThrow(() -> new MonitorItemNotFoundException("监控项不存在：" + id));
        Validated v = validate(tenant, input, id);
        MonitorItem item = new MonitorItem(
                existing.id(),
                tenant,
                v.name(),
                new MonitorItem.Config(
                        v.kind(), v.spec().target(), v.spec().metric(), v.spec().threshold()),
                v.intervalMinutes(),
                v.repeatMinutes(),
                v.enabled(),
                new MonitorItem.RunState(
                        existing.state().status(),
                        existing.state().lastCheckedAt(),
                        existing.state().lastDetail(),
                        existing.state().lastNotifiedAt(),
                        now),
                v.channelIds(),
                existing.createdBy(),
                existing.createdAt(),
                caller.id(),
                now);
        String detail =
                AuditDetails.of("name", v.name(), "kind", v.kind().name(), "enabled", v.enabled(), "result", "updated");
        unitOfWork.run(() -> {
            store.update(item);
            audit.append(AuditEvent.of(tenant, caller.id(), UPDATE_VERB, "monitor/" + id, detail, now));
            return null;
        });
        return item;
    }

    public void delete(Principal caller, TenantId tenant, UUID id, Instant now) {
        RoleBasedAuthorizer.require(caller, WRITE_ACTION, tenant);
        MonitorItem existing =
                store.find(tenant, id).orElseThrow(() -> new MonitorItemNotFoundException("监控项不存在：" + id));
        String detail = AuditDetails.of(
                "name", existing.name(), "kind", existing.config().kind().name(), "result", "deleted");
        unitOfWork.run(() -> {
            store.delete(tenant, id);
            audit.append(AuditEvent.of(tenant, caller.id(), DELETE_VERB, "monitor/" + id, detail, now));
            return null;
        });
    }

    private Validated validate(TenantId tenant, ItemInput input, UUID exceptId) {
        if (input == null) {
            throw new IllegalArgumentException("监控项内容不能为空");
        }
        String name = MonitorItem.requireName(input.name());
        if (store.nameTaken(tenant, name, exceptId)) {
            throw new MonitorNameTakenException("已存在同名监控项：" + name);
        }
        MonitorKind kind = input.kind() == null ? null : input.kind();
        MonitorTargets.Spec spec = MonitorTargets.normalize(kind, input.target(), input.metric(), input.threshold());
        int interval = MonitorItem.requireInterval(input.intervalMinutes());
        int repeat = MonitorItem.optionalRepeat(input.repeatMinutes());
        boolean enabled = input.enabled() == null || input.enabled();
        List<UUID> channelIds = validateChannels(tenant, input.channelIds());
        return new Validated(name, kind, spec, interval, repeat, enabled, channelIds);
    }

    private List<UUID> validateChannels(TenantId tenant, List<UUID> requested) {
        if (requested == null || requested.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<UUID> unique = new LinkedHashSet<>();
        for (UUID channelId : requested) {
            if (channelId != null) {
                unique.add(channelId);
            }
        }
        if (unique.size() > MonitorItem.MAX_CHANNELS) {
            throw new IllegalArgumentException("最多绑定 " + MonitorItem.MAX_CHANNELS + " 个通知渠道");
        }
        List<UUID> out = new ArrayList<>(unique.size());
        for (UUID channelId : unique) {
            if (channels.find(tenant, channelId).isEmpty()) {
                throw new IllegalArgumentException("通知渠道不存在或不属于当前工作空间：" + channelId);
            }
            out.add(channelId);
        }
        return out;
    }

    private record Validated(
            String name,
            MonitorKind kind,
            MonitorTargets.Spec spec,
            int intervalMinutes,
            int repeatMinutes,
            boolean enabled,
            List<UUID> channelIds) {
        Validated {
            Objects.requireNonNull(kind); // validated by MonitorTargets.normalize
        }
    }
}
