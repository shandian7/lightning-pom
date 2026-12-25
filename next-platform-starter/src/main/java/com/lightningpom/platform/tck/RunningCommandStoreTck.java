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
package com.lightningpom.platform.tck;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.RunningCommandStore.Running;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Conformance suite for the mirror of what a machine says it is running.
 *
 * <p>The claims are about set membership and two timestamps, because that is all this table is allowed to
 * claim: the report is the machine's own words at the beat that carried them, and a row that outlives its
 * report is not a record but a stale answer to a live question.
 */
public abstract class RunningCommandStoreTck {

    protected static final Instant BASE_INSTANT = Instant.parse("2026-11-07T00:00:00Z");
    protected static final Duration KEEP = RunningCommandStore.REPORT_KEEP;

    protected static final TenantId TENANT = TenantId.STANDALONE;
    protected static final AgentId AGENT = AgentId.random();

    protected abstract RunningCommandStore freshStore();

    @Test
    void aReportIsReadableAsGiven() {
        RunningCommandStore store = freshStore();

        store.report(TENANT, AGENT, List.of("c-1", "c-2"), BASE_INSTANT);

        List<Running> listed = store.list(TENANT, AGENT, 10);
        assertEquals(
                List.of("c-1", "c-2"), listed.stream().map(Running::commandId).toList());
        assertEquals(AGENT, listed.getFirst().agent());
        assertEquals(BASE_INSTANT, listed.getFirst().firstReportedAt());
        assertEquals(BASE_INSTANT, listed.getFirst().reportedAt());
    }

    /**
     * An idle machine says so, and the mirror has to become idle too: rows that survive a report which does not
     * name them keep telling an operator the box is busy when the box has already answered "nothing".
     */
    @Test
    void anEmptyReportClearsThatAgentWithoutTouchingAnother() {
        RunningCommandStore store = freshStore();
        AgentId other = AgentId.random();
        store.report(TENANT, AGENT, List.of("c-mine"), BASE_INSTANT);
        store.report(TENANT, other, List.of("c-theirs"), BASE_INSTANT);

        store.report(TENANT, AGENT, List.of(), BASE_INSTANT.plusSeconds(15));

        assertEquals(
                List.of(), store.list(TENANT, AGENT, 10), "the idle report left a row claiming a command is running");
        assertEquals(
                List.of("c-theirs"),
                store.list(TENANT, other, 10).stream().map(Running::commandId).toList(),
                "one machine's beat cleared another machine's rows");
    }

    @Test
    void anIdTheMachineStoppedNamingStopsBeingReported() {
        RunningCommandStore store = freshStore();
        store.report(TENANT, AGENT, List.of("c-long", "c-short"), BASE_INSTANT);

        store.report(TENANT, AGENT, List.of("c-long"), BASE_INSTANT.plusSeconds(15));

        assertEquals(
                List.of("c-long"),
                store.list(TENANT, AGENT, 10).stream().map(Running::commandId).toList());
    }

    /**
     * The two timestamps answer two questions. Collapsing them into one lets the beat interval reset "how long
     * has this been going" every fifteen seconds, and an operator reading a stuck command would be told it just
     * started.
     */
    @Test
    void aRefreshKeepsTheFirstReportAndMovesTheLast() {
        RunningCommandStore store = freshStore();
        store.report(TENANT, AGENT, List.of("c-1"), BASE_INSTANT);

        store.report(TENANT, AGENT, List.of("c-1"), BASE_INSTANT.plusSeconds(300));

        Running row = store.list(TENANT, AGENT, 10).getFirst();
        assertEquals(BASE_INSTANT, row.firstReportedAt(), "the beat reset how long this command has been running");
        assertEquals(BASE_INSTANT.plusSeconds(300), row.reportedAt());
    }

    /**
     * The key names the tenant, which is what makes the abort inbox's collision refusal unnecessary here: two
     * tenants reporting the same id describe two different machines' claims, and neither may rewrite the other.
     */
    @Test
    void twoTenantsReportingOneIdKeepSeparateRows() {
        RunningCommandStore store = freshStore();
        TenantId other = new TenantId(UUID.randomUUID());
        AgentId otherAgent = AgentId.random();

        store.report(TENANT, AGENT, List.of("c-shared"), BASE_INSTANT);
        store.report(other, otherAgent, List.of("c-shared"), BASE_INSTANT.plusSeconds(30));

        assertEquals(BASE_INSTANT, store.list(TENANT, AGENT, 10).getFirst().firstReportedAt());
        assertEquals(otherAgent, store.list(other, otherAgent, 10).getFirst().agent());
        assertEquals(
                2,
                store.list(TENANT, AGENT, 10).size()
                        + store.list(other, otherAgent, 10).size());

        store.report(TENANT, AGENT, List.of(), BASE_INSTANT.plusSeconds(60));
        assertEquals(List.of(), store.list(TENANT, AGENT, 10), "one tenant's idle report cleared the other's row");
        assertEquals(1, store.list(other, otherAgent, 10).size());
    }

    @Test
    void thePageIsBoundedAndTheCallerIsToldNothingMore() {
        RunningCommandStore store = freshStore();
        store.report(TENANT, AGENT, List.of("c-1", "c-2", "c-3"), BASE_INSTANT);

        assertEquals(
                2,
                store.list(TENANT, AGENT, 2).size(),
                "the limit is what keeps this a page rather than an enumeration of a machine's work");
    }

    /**
     * What the collector is actually for. Every row of one agent carries the same `reportedAt`, because one
     * beat restates the whole set - so within a machine that is still beating, set membership already removes
     * what stopped running. The rows nobody else can reach belong to machines that stopped beating entirely,
     * and those are what the window prunes, fleet-wide, on some other agent's next beat.
     *
     * <p>The boundary row is reported exactly at the cutoff and must survive: "strictly older" and "not newer"
     * differ on that one row, and a window whose edge nothing can distinguish is a constant, not a rule.
     */
    @Test
    void theCollectorDropsOnlyMachinesThatStoppedReportingInsideTheWindow() {
        RunningCommandStore store = freshStore();
        Instant now = BASE_INSTANT.plusSeconds(KEEP.toSeconds() + 1);
        AgentId gone = AgentId.random();
        AgentId onTheCut = AgentId.random();
        store.report(TENANT, gone, List.of("c-stale"), BASE_INSTANT);
        store.report(TENANT, AGENT, List.of("c-live"), BASE_INSTANT);
        store.report(TENANT, onTheCut, List.of("c-on-the-cut"), now.minus(KEEP));

        // The live machine beats again inside the window; the one that went silent does not.
        store.report(TENANT, AGENT, List.of("c-live"), now);

        assertEquals(1, store.collect(now, KEEP), "the prune took the wrong row, or took none");
        assertEquals(
                List.of(),
                store.list(TENANT, gone, 10),
                "a machine that stopped beating keeps telling an operator it is busy");
        assertEquals(
                List.of("c-live"),
                store.list(TENANT, AGENT, 10).stream()
                        .map(RunningCommandStore.Running::commandId)
                        .toList(),
                "the collector took a row a beat had just refreshed");
        assertEquals(
                1,
                store.list(TENANT, onTheCut, 10).size(),
                "a row exactly at the cutoff is outside the window; the cut is supposed to be strict");
        assertEquals(0, store.collect(now, KEEP));
    }
}
