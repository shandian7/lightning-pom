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
package com.lightningpom.observability.controlplane.controller;

import com.lightningpom.core.security.Principal;
import com.lightningpom.observability.core.monitor.MonitorCheck;
import com.lightningpom.observability.core.monitor.MonitorItem;
import com.lightningpom.observability.core.monitor.MonitorKind;
import com.lightningpom.observability.core.monitor.MonitorNotification;
import com.lightningpom.observability.core.usecase.ManageMonitorItemsUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Monitor items: list, create, edit, delete, check history and notification records. Reading needs
 * {@code READ_ALERTS}; every write needs {@code MANAGE_ALERTS}, and the use case leaves the audit record.
 */
@RestController
@RequestMapping("/api/v1/monitor-items")
public class MonitorController {

    private final ManageMonitorItemsUseCase items;
    private final Clock clock;

    public MonitorController(ManageMonitorItemsUseCase items, Clock clock) {
        this.items = items;
        this.clock = clock;
    }

    @GetMapping
    public MonitorItemList list(@AuthenticationPrincipal Principal caller) {
        return new MonitorItemList(items.list(caller, caller.tenant()).stream()
                .map(MonitorController::itemView)
                .toList());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public MonitorItemView create(@AuthenticationPrincipal Principal caller, @RequestBody MonitorItemBody body) {
        MonitorItem item = items.create(caller, caller.tenant(), input(body), clock.instant());
        return itemView(item);
    }

    @GetMapping("/{itemId}")
    public MonitorItemView find(@AuthenticationPrincipal Principal caller, @PathVariable String itemId) {
        return itemView(items.find(caller, caller.tenant(), uuid(itemId)));
    }

    @PutMapping("/{itemId}")
    public MonitorItemView update(
            @AuthenticationPrincipal Principal caller, @PathVariable String itemId, @RequestBody MonitorItemBody body) {
        return itemView(items.update(caller, caller.tenant(), uuid(itemId), input(body), clock.instant()));
    }

    @DeleteMapping("/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable String itemId) {
        items.delete(caller, caller.tenant(), uuid(itemId), clock.instant());
    }

    @GetMapping("/{itemId}/checks")
    public MonitorCheckList checks(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String itemId,
            @RequestParam(required = false) Long fromEpochMillis,
            @RequestParam(required = false) Long toEpochMillis,
            @RequestParam(required = false) Integer limit) {
        return new MonitorCheckList(
                items.checks(caller, caller.tenant(), uuid(itemId), fromEpochMillis, toEpochMillis, limit).stream()
                        .map(MonitorController::checkView)
                        .toList());
    }

    @GetMapping("/{itemId}/notifications")
    public MonitorNotificationList notifications(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String itemId,
            @RequestParam(required = false) Integer limit) {
        return new MonitorNotificationList(items.notifications(caller, caller.tenant(), uuid(itemId), limit).stream()
                .map(MonitorController::notificationView)
                .toList());
    }

    private static ManageMonitorItemsUseCase.ItemInput input(MonitorItemBody body) {
        if (body == null) {
            throw new IllegalArgumentException("监控项内容不能为空");
        }
        MonitorKind kind = null;
        if (body.kind() != null && !body.kind().isBlank()) {
            try {
                kind = MonitorKind.valueOf(body.kind().trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException _) {
                throw new IllegalArgumentException("不支持的监控类型：" + body.kind());
            }
        }
        List<UUID> channelIds = body.channelIds() == null
                ? List.of()
                : body.channelIds().stream().map(MonitorController::uuid).toList();
        return new ManageMonitorItemsUseCase.ItemInput(
                body.name(),
                kind,
                body.target(),
                body.metric(),
                body.threshold(),
                body.intervalMinutes(),
                body.repeatMinutes(),
                body.enabled(),
                channelIds);
    }

    private static UUID uuid(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException _) {
            throw new IllegalArgumentException("无效的标识：" + raw);
        }
    }

    private static MonitorItemView itemView(MonitorItem item) {
        return new MonitorItemView(
                item.id().toString(),
                item.name(),
                new MonitorItemSpecView(
                        item.config().kind().name(),
                        item.config().target(),
                        item.config().metric(),
                        item.config().threshold(),
                        item.intervalMinutes(),
                        item.repeatMinutes()),
                item.enabled(),
                new MonitorStateView(
                        item.state().status().name(),
                        epoch(item.state().lastCheckedAt()),
                        item.state().lastDetail(),
                        epoch(item.state().lastNotifiedAt()),
                        item.state().nextCheckAt().toEpochMilli()),
                item.channelIds().stream().map(UUID::toString).toList(),
                item.createdBy(),
                item.createdAt().toEpochMilli(),
                item.updatedBy(),
                item.updatedAt().toEpochMilli());
    }

    private static MonitorCheckView checkView(MonitorCheck check) {
        return new MonitorCheckView(
                check.id().toString(),
                check.checkedAt().toEpochMilli(),
                check.status().name(),
                check.value(),
                check.message(),
                check.durationMillis());
    }

    private static MonitorNotificationView notificationView(MonitorNotification n) {
        return new MonitorNotificationView(
                n.id().toString(),
                n.channelId().toString(),
                n.kind().name(),
                n.status().name(),
                n.attempts(),
                n.lastError(),
                n.createdAt().toEpochMilli(),
                epoch(n.sentAt()));
    }

    private static Long epoch(Instant instant) {
        return instant == null ? null : instant.toEpochMilli();
    }

    public record MonitorItemBody(
            String name,
            String kind,
            String target,
            String metric,
            Integer threshold,
            Integer intervalMinutes,
            Integer repeatMinutes,
            Boolean enabled,
            List<String> channelIds) {}

    public record MonitorItemList(List<MonitorItemView> records) {}

    public record MonitorCheckList(List<MonitorCheckView> records) {}

    public record MonitorNotificationList(List<MonitorNotificationView> records) {}

    public record MonitorItemView(
            String id,
            String name,
            MonitorItemSpecView spec,
            boolean enabled,
            MonitorStateView state,
            List<String> channelIds,
            String createdBy,
            long createdAtEpochMillis,
            String updatedBy,
            long updatedAtEpochMillis) {}

    public record MonitorItemSpecView(
            String kind, String target, String metric, Integer threshold, int intervalMinutes, int repeatMinutes) {}

    public record MonitorStateView(
            String status,
            Long lastCheckedAtEpochMillis,
            String lastDetail,
            Long lastNotifiedAtEpochMillis,
            long nextCheckAtEpochMillis) {}

    public record MonitorCheckView(
            String id, long checkedAtEpochMillis, String status, Double value, String message, int durationMillis) {}

    public record MonitorNotificationView(
            String id,
            String channelId,
            String kind,
            String status,
            int attempts,
            String lastError,
            long createdAtEpochMillis,
            Long sentAtEpochMillis) {}
}
