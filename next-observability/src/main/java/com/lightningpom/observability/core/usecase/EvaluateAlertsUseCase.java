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
import com.lightningpom.core.alert.AlertLeaseStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.observability.core.alert.AlertDelivery;
import com.lightningpom.observability.core.alert.AlertDeliveryKind;
import com.lightningpom.observability.core.alert.AlertDeliveryStatus;
import com.lightningpom.observability.core.alert.AlertDeliveryStore;
import com.lightningpom.observability.core.alert.AlertEvent;
import com.lightningpom.observability.core.alert.AlertEventState;
import com.lightningpom.observability.core.alert.AlertPredicates;
import com.lightningpom.observability.core.alert.AlertRule;
import com.lightningpom.observability.core.alert.AlertRuleStore;
import com.lightningpom.observability.core.alert.AlertSnapshot;
import com.lightningpom.observability.core.alert.AlertSnapshotSource;
import com.lightningpom.observability.core.alert.AlertState;
import com.lightningpom.observability.core.alert.AlertStateStore;
import com.lightningpom.observability.core.alert.AlertStateValue;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * The machine entry: one pass claims a few tenants, reads their facts once, advances each rule's state machine
 * and writes the transitions. It never writes the audit chain and never invents a Principal.
 *
 * <p>UNKNOWN keeps the current state and records nothing; a missing target on a complete snapshot counts as a
 * clean read and advances the resolve hysteresis by one.
 */
public final class EvaluateAlertsUseCase {

    static final int TENANTS_PER_PASS = 50;
    static final Duration LEASE = Duration.ofMinutes(2);

    private final AlertRuleStore rules;
    private final AlertStateStore states;
    private final AlertLeaseStore leases;
    private final AlertSnapshotSource snapshots;
    private final AlertDeliveryStore deliveries;
    private final DeliverAlertsUseCase deliver;
    private final UnitOfWork unitOfWork;

    public EvaluateAlertsUseCase(
            AlertRuleStore rules,
            AlertStateStore states,
            AlertLeaseStore leases,
            AlertSnapshotSource snapshots,
            AlertDeliveryStore deliveries,
            DeliverAlertsUseCase deliver,
            UnitOfWork unitOfWork) {
        this.rules = rules;
        this.states = states;
        this.leases = leases;
        this.snapshots = snapshots;
        this.deliveries = deliveries;
        this.deliver = deliver;
        this.unitOfWork = unitOfWork;
    }

    public int evaluateDue(Instant now, String instance) {
        return evaluateDue(now, instance, failure -> {});
    }

    /**
     * One tenant whose evaluation throws must not end the pass for every tenant behind it. The lease is
     * released in the finally either way, so the failed tenant is simply due again next pass; the caller's
     * failure hook is where a deployment records that the pass was not clean.
     */
    public int evaluateDue(Instant now, String instance, Consumer<RuntimeException> onFailure) {
        int evaluated = 0;
        for (TenantId tenant : leases.due(now, TENANTS_PER_PASS)) {
            if (!leases.claim(tenant, instance, now, now.plus(LEASE))) {
                continue;
            }
            try {
                evaluateTenant(tenant, now, instance);
                evaluated++;
            } catch (RuntimeException failure) {
                onFailure.accept(failure);
            } finally {
                leases.finish(tenant, instance, now);
            }
        }
        return evaluated;
    }

    private void evaluateTenant(TenantId tenant, Instant now, String instance) {
        AlertSnapshot snapshot = snapshots.build(tenant, now);
        for (AlertRule rule : rules.listEnabled(tenant)) {
            List<AlertState> existing = states.list(tenant, rule.id());
            List<AlertPredicates.Candidate> candidates = AlertPredicates.evaluate(rule, snapshot);
            unitOfWork.run(() -> {
                advance(tenant, rule, snapshot, existing, candidates, now, instance);
                return null;
            });
        }
        deliver.deliverDue(tenant, now, 20);
    }

    private void advance(
            TenantId tenant,
            AlertRule rule,
            AlertSnapshot snapshot,
            List<AlertState> existing,
            List<AlertPredicates.Candidate> candidates,
            Instant now,
            String instance) {
        Map<String, AlertState> old = new LinkedHashMap<>();
        for (AlertState state : existing) {
            old.put(state.targetKey(), state);
        }
        Map<String, AlertPredicates.Candidate> byTarget = new LinkedHashMap<>();
        for (AlertPredicates.Candidate candidate : candidates) {
            byTarget.put(candidate.targetKey(), candidate);
        }
        Set<String> targets = new HashSet<>(old.keySet());
        targets.addAll(byTarget.keySet());
        for (String target : targets) {
            AlertPredicates.Candidate candidate = byTarget.get(target);
            AlertState previous = old.get(target);
            if (candidate == null) {
                if (previous == null) {
                    continue;
                }
                candidate = snapshot.completeFor(rule.type())
                        ? new AlertPredicates.Candidate(
                                target, previous.lastValue(), previous.lastThreshold(), AlertPredicates.Verdict.FALSE)
                        : new AlertPredicates.Candidate(
                                target,
                                previous.lastValue(),
                                previous.lastThreshold(),
                                AlertPredicates.Verdict.UNKNOWN);
            }
            switch (candidate.verdict()) {
                case TRUE -> firing(tenant, rule, previous, candidate, now, instance);
                case FALSE -> clean(tenant, rule, previous, candidate, now, instance);
                case UNKNOWN -> unknown(tenant, rule, previous, candidate, now, instance);
            }
        }
    }

    private void firing(
            TenantId tenant,
            AlertRule rule,
            AlertState previous,
            AlertPredicates.Candidate candidate,
            Instant now,
            String instance) {
        if (previous == null || previous.state() != AlertStateValue.FIRING) {
            AlertEvent event = event(tenant, rule, candidate, AlertEventState.FIRING, false, now, instance);
            states.append(event);
            enqueue(tenant, rule, event, now);
            states.upsert(new AlertState(
                    tenant,
                    rule.id(),
                    candidate.targetKey(),
                    AlertStateValue.FIRING,
                    now,
                    candidate.value(),
                    candidate.threshold(),
                    false,
                    now,
                    instance,
                    0));
        } else {
            // Already firing. The rule's repeatMinutes says how often a still-firing target is worth telling
            // someone about; the anchor is the last FIRING event, not the state row (which is upserted every
            // pass and would therefore always look fresh). Silenced rules still record the event - enqueue()
            // decides whether it becomes a delivery.
            Instant anchor = states.lastFiringEventAt(tenant, rule.id(), candidate.targetKey())
                    .orElse(previous.since());
            if (Duration.between(anchor, now).toMinutes() >= rule.repeatMinutes()) {
                AlertEvent repeat = event(tenant, rule, candidate, AlertEventState.FIRING, false, now, instance);
                states.append(repeat);
                enqueue(tenant, rule, repeat, now);
            }
            states.upsert(new AlertState(
                    tenant,
                    rule.id(),
                    candidate.targetKey(),
                    AlertStateValue.FIRING,
                    previous.since(),
                    candidate.value(),
                    candidate.threshold(),
                    false,
                    now,
                    instance,
                    0));
        }
    }

    private void clean(
            TenantId tenant,
            AlertRule rule,
            AlertState previous,
            AlertPredicates.Candidate candidate,
            Instant now,
            String instance) {
        if (previous == null || previous.state() != AlertStateValue.FIRING) {
            return;
        }
        int clean = previous.consecutiveClean() + 1;
        if (clean >= rule.resolveAfterClean()) {
            AlertEvent event = event(tenant, rule, candidate, AlertEventState.RESOLVED, false, now, instance);
            states.append(event);
            enqueue(tenant, rule, event, now);
            states.delete(tenant, rule.id(), candidate.targetKey());
            return;
        }
        states.upsert(new AlertState(
                tenant,
                rule.id(),
                candidate.targetKey(),
                AlertStateValue.FIRING,
                previous.since(),
                candidate.value(),
                candidate.threshold(),
                false,
                now,
                instance,
                clean));
    }

    private void unknown(
            TenantId tenant,
            AlertRule rule,
            AlertState previous,
            AlertPredicates.Candidate candidate,
            Instant now,
            String instance) {
        if (previous == null) {
            return;
        }
        states.upsert(new AlertState(
                tenant,
                rule.id(),
                candidate.targetKey(),
                previous.state(),
                previous.since(),
                candidate.value(),
                candidate.threshold(),
                true,
                now,
                instance,
                previous.consecutiveClean()));
    }

    private void enqueue(TenantId tenant, AlertRule rule, AlertEvent event, Instant now) {
        // Silence suppresses delivery only: the event and the state still advance, so the chain records what
        // happened and RESOLVED is still detected. This is what the API has always promised ("silence presses
        // delivery, events and state keep moving"); the flag was stored and shown but nothing read
        // it, so a silenced rule went on notifying.
        if (rule.silentUntil() != null && rule.silentUntil().isAfter(now)) {
            return;
        }
        if (event.state() == AlertEventState.RESOLVED && !rule.notifyOnResolve()) {
            return;
        }
        for (UUID channelId : rule.channelIds()) {
            deliveries.create(new AlertDelivery(
                    UUID.randomUUID(),
                    tenant,
                    event.id(),
                    channelId,
                    AlertDeliveryKind.ALERT,
                    AlertDeliveryStatus.PENDING,
                    0,
                    0,
                    now,
                    null,
                    null,
                    now));
        }
    }

    private static AlertEvent event(
            TenantId tenant,
            AlertRule rule,
            AlertPredicates.Candidate candidate,
            AlertEventState state,
            boolean untrusted,
            Instant now,
            String instance) {
        return new AlertEvent(
                UUID.randomUUID(),
                tenant,
                rule.id(),
                candidate.targetKey(),
                state,
                candidate.value(),
                candidate.threshold(),
                untrusted,
                now,
                instance);
    }
}
