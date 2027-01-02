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
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.observability.core.monitor.MonitorCheck;
import com.lightningpom.observability.core.monitor.MonitorItem;
import com.lightningpom.observability.core.monitor.MonitorNotification;
import com.lightningpom.observability.core.monitor.MonitorProbe;
import com.lightningpom.observability.core.monitor.MonitorProbeResult;
import com.lightningpom.observability.core.monitor.MonitorStatus;
import com.lightningpom.observability.core.monitor.MonitorStore;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Runs the due monitor checks of every tenant and delivers the notifications those checks queued.
 *
 * <p>Each due run is claimed first by moving the item's next-check time with a compare-and-set, so two
 * control-plane instances scanning the same tenant never probe the same run twice. The transition rules are
 * the alert domain's: an item that turns DOWN notifies, an item still DOWN repeats only after its repeat
 * window has elapsed (no notification storm while an outage lasts), and an item that comes back UP notifies
 * recovery once.
 */
public final class RunMonitorChecksUseCase {

    public static final int MAX_ITEMS_PER_TENANT = 20;
    public static final int MAX_NOTIFICATIONS_PER_PASS = 20;

    private final MonitorStore store;
    private final MonitorProbe probe;
    private final AlertChannelStore channels;
    private final AlertChannelCipher cipher;
    private final AlertChannelSender sender;

    public RunMonitorChecksUseCase(
            MonitorStore store,
            MonitorProbe probe,
            AlertChannelStore channels,
            AlertChannelCipher cipher,
            AlertChannelSender sender) {
        this.store = store;
        this.probe = probe;
        this.channels = channels;
        this.cipher = cipher;
        this.sender = sender;
    }

    /** One pass: due checks for every tenant, then one batch of queued notifications. Returns checks run. */
    public int runDue(Instant now) {
        int ran = 0;
        for (TenantId tenant : store.tenantsWithDue(now)) {
            for (MonitorItem item : store.due(tenant, now, MAX_ITEMS_PER_TENANT)) {
                if (runOne(item, now)) {
                    ran++;
                }
            }
        }
        deliverPending(now);
        return ran;
    }

    private boolean runOne(MonitorItem item, Instant now) {
        Instant newNext = now.plus(Duration.ofMinutes(item.intervalMinutes()));
        if (!store.claim(item.tenant(), item.id(), item.state().nextCheckAt(), newNext)) {
            return false;
        }
        long started = System.nanoTime();
        MonitorProbeResult result;
        try {
            result = probe.probe(item, now);
        } catch (IllegalArgumentException | IllegalStateException failed) {
            result = MonitorProbeResult.down(null, "探测执行失败：" + failed.getClass().getSimpleName());
        }
        int durationMillis = (int) Math.min(Integer.MAX_VALUE, (System.nanoTime() - started) / 1_000_000L);

        MonitorStatus previous = item.state().status();
        MonitorStatus next = result.status();
        Instant lastNotified = item.state().lastNotifiedAt();
        boolean notifyDown = false;
        boolean notifyRecovery = false;
        if (next == MonitorStatus.DOWN) {
            if (previous != MonitorStatus.DOWN) {
                notifyDown = true;
            } else if (lastNotified == null
                    || !now.isBefore(lastNotified.plus(Duration.ofMinutes(item.repeatMinutes())))) {
                notifyDown = true;
            }
        } else if (previous == MonitorStatus.DOWN) {
            notifyRecovery = true;
        }
        if (notifyDown || notifyRecovery) {
            lastNotified = now;
        }
        MonitorItem after = item.afterCheck(next, now, result.message(), lastNotified, newNext);
        MonitorCheck check = new MonitorCheck(
                UUID.randomUUID(),
                item.tenant(),
                item.id(),
                now,
                next,
                result.value(),
                result.message(),
                durationMillis);
        store.recordCheck(check, after);
        if (notifyDown) {
            enqueue(item, MonitorNotification.Kind.DOWN, now);
        } else if (notifyRecovery) {
            enqueue(item, MonitorNotification.Kind.RECOVERY, now);
        }
        return true;
    }

    private void enqueue(MonitorItem item, MonitorNotification.Kind kind, Instant now) {
        for (UUID channelId : item.channelIds()) {
            store.enqueue(new MonitorNotification(
                    UUID.randomUUID(),
                    item.tenant(),
                    item.id(),
                    channelId,
                    kind,
                    MonitorNotification.Status.PENDING,
                    0,
                    null,
                    now,
                    null));
        }
    }

    private void deliverPending(Instant now) {
        for (MonitorNotification n : store.pending(MAX_NOTIFICATIONS_PER_PASS)) {
            deliverOne(n, now);
        }
    }

    private void deliverOne(MonitorNotification n, Instant now) {
        Optional<MonitorItem> item = store.find(n.tenant(), n.itemId());
        if (item.isEmpty()) {
            store.settleNotification(
                    n.tenant(), n.id(), MonitorNotification.Status.DEAD, n.attempts() + 1, "监控项已删除", now);
            return;
        }
        Optional<AlertChannel> found = channels.find(n.tenant(), n.channelId());
        if (found.isEmpty() || !found.get().enabled()) {
            store.settleNotification(
                    n.tenant(), n.id(), MonitorNotification.Status.DEAD, n.attempts() + 1, "通知渠道不存在或已停用", now);
            return;
        }
        AlertChannel channel = found.get();
        AlertChannelConfig config;
        try {
            config = cipher.open(channel.config());
        } catch (RuntimeException _) {
            store.settleNotification(
                    n.tenant(), n.id(), MonitorNotification.Status.DEAD, n.attempts() + 1, "通知渠道凭证无法读取", now);
            return;
        }
        MonitorItem target = item.get();
        String subject = messageSubject(target, n);
        String body = messageBody(target, n);
        AlertChannelSender.Delivery delivery;
        try {
            delivery = sender.send(channel, config, subject, body, now);
        } catch (IllegalArgumentException | IllegalStateException failed) {
            delivery = new AlertChannelSender.Delivery(false, failed.getClass().getSimpleName(), true);
        }
        if (delivery.sent()) {
            store.settleNotification(n.tenant(), n.id(), MonitorNotification.Status.SENT, n.attempts() + 1, null, now);
        } else {
            store.settleNotification(
                    n.tenant(),
                    n.id(),
                    MonitorNotification.Status.DEAD,
                    n.attempts() + 1,
                    delivery.detail() == null ? "发送失败" : delivery.detail(),
                    null);
        }
    }

    private static String messageSubject(MonitorItem item, MonitorNotification n) {
        String state = switch (n.kind()) {
            case DOWN -> "异常";
            case RECOVERY -> "恢复";
        };
        return "[LightningPom] 监控" + state + " · " + item.name();
    }

    private static String messageBody(MonitorItem item, MonitorNotification n) {
        String state = switch (n.kind()) {
            case DOWN -> "异常";
            case RECOVERY -> "已恢复";
        };
        String reason = n.kind() == MonitorNotification.Kind.DOWN
                ? (item.state().lastDetail() == null ? "检查未通过" : item.state().lastDetail())
                : "检查已恢复正常";
        return String.join(
                "\n",
                "监控项：" + item.name(),
                "监控类型：" + item.config().kind().name(),
                "检查目标：" + item.config().target(),
                "状态：" + state,
                "异常原因：" + reason,
                "发生时间：" + n.createdAt());
    }
}
