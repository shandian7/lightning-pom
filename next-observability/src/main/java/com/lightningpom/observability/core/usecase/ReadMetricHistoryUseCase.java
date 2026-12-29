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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.observation.MetricStep;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.observability.core.observation.MetricPoint;
import com.lightningpom.observability.core.port.MetricHistoryStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Reads one machine's metric history inside a bounded window.
 *
 * <p>The tenant comes from the session and the machine must belong to it; an id from another tenant is the
 * same 404 as an id nobody ever enrolled, so the route cannot be used to probe. The window is validated here
 * rather than in the controller because it is a product rule: raw is a 24-hour view, 5-minute rollups a
 * seven-day one, and a query that asks for more points than the response budget is refused rather than
 * silently truncated.
 *
 * <p>Whether a window still falls inside the retention is judged by its end, not its start: the caller
 * generates {@code [from, to]} before the request reaches this machine, so measuring {@code from} against
 * this server's {@code now} refuses a window that is exactly one retention period long - the console's own
 * seven-day tab answered 400 on every click for exactly this reason.
 */
public final class ReadMetricHistoryUseCase {

    public static final Action ACTION = Action.READ_AGENTS;

    public static final Duration RAW_WINDOW = Duration.ofHours(24);
    public static final Duration MAX_WINDOW = Duration.ofDays(7);

    /**
     * The response budget. Seven days at five-minute resolution is 2,016 buckets; the design's round 2,000
     * would make the console's own 7-day tab fail on a complete dataset, so the budget is the exact bucket
     * count and the overflow check keeps its promise (one more point is a 400, not a truncated page).
     */
    public static final int MAX_POINTS = 2_016;

    private final AgentStore agents;
    private final MetricHistoryStore history;

    public ReadMetricHistoryUseCase(AgentStore agents, MetricHistoryStore history) {
        this.agents = agents;
        this.history = history;
    }

    public History read(
            Principal caller,
            TenantId tenant,
            AgentId agentId,
            Instant from,
            Instant to,
            MetricStep step,
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        validateWindow(from, to, step, now);
        AgentRecord agent = agents.findById(tenant, agentId)
                .orElseThrow(() -> new AgentNotFoundException("no machine " + agentId + " in this tenant"));
        List<MetricPoint> points = loadPoints(tenant, agent.id(), from, to, step);
        if (points.size() > MAX_POINTS) {
            throw new IllegalArgumentException(
                    "the metric window asks for " + points.size() + " points; the response budget is " + MAX_POINTS);
        }
        return new History(agent.id(), step.wireName(), from, to, points);
    }

    private static void validateWindow(Instant from, Instant to, MetricStep step, Instant now) {
        validateWindowShape(from, to, step);
        validateRetention(from, to, step, now);
    }

    private static void validateWindowShape(Instant from, Instant to, MetricStep step) {
        if (from == null || to == null || !from.isBefore(to)) {
            throw new IllegalArgumentException("from must be before to");
        }
        if (step == null) {
            throw new IllegalArgumentException("step must be raw or 5m");
        }
        if (from.toEpochMilli() < 0 || to.toEpochMilli() < 0) {
            throw new IllegalArgumentException("the window cannot be before the epoch");
        }
        if (Duration.between(from, to).compareTo(MAX_WINDOW) > 0) {
            throw new IllegalArgumentException("the metric window is at most seven days");
        }
    }

    private static void validateRetention(Instant from, Instant to, MetricStep step, Instant now) {
        // Both ends inclusive and the retention is judged at the end of the window: the request was
        // generated before this machine saw it, so a start measured against this server's now walks the
        // boundary forward with every millisecond in flight and would refuse the windows the console asks
        // for - a full seven days at five-minute buckets is 2,016 points, exactly the response budget.
        if (step == MetricStep.RAW) {
            if (Duration.between(from, to).compareTo(RAW_WINDOW) > 0 || to.isBefore(now.minus(RAW_WINDOW))) {
                throw new IllegalArgumentException("raw samples are available for the last 24 hours only");
            }
        } else if (to.isBefore(now.minus(MAX_WINDOW))) {
            throw new IllegalArgumentException("rollups are available for the last seven days only");
        }
    }

    private List<MetricPoint> loadPoints(TenantId tenant, AgentId agentId, Instant from, Instant to, MetricStep step) {
        return step == MetricStep.RAW
                ? history.samples(tenant, agentId, from, to, MAX_POINTS + 2)
                : history.rollups(tenant, agentId, from, to, MAX_POINTS + 2);
    }

    /** One answer: the echo of the window and the points it held. */
    public record History(AgentId agentId, String step, Instant from, Instant to, List<MetricPoint> points) {

        public History {
            points = List.copyOf(points);
        }
    }
}
