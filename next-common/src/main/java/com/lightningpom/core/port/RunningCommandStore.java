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
package com.lightningpom.core.port;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * A mirror of what each machine said it is running, written by the instance holding the session and readable
 * from every instance.
 *
 * <p>The report already exists: {@code Heartbeat.runningCommands} names the ids, and both reconciling a lost
 * result and delivering a filed abort act on it. What did not exist is a
 * way for <em>another</em> instance to see it. An operator asking "what is on that box, and what id do I name
 * to stop it" may be talking to any of them, and a per-instance answer of "nothing" about a machine another
 * instance is serving is not an empty list but a false one.
 *
 * <p>Deliberately not a command ledger. There is no state, no terminal record and no argv: a row exists only
 * while the machine keeps saying that id is running, which is the whole honest content of this table. Adding
 * lifecycle would mean a writer for outcomes, which is the shape this store declines.
 *
 * <p>{@code argv} is absent by decision, not by omission. Ids and timestamps let an operator stop something;
 * a command line names paths, hosts and secrets on a customer machine, and this is now readable by a
 * monitoring role. The bound that keeps it that way is {@code ListRunningCommandsUseCase}.
 */
public interface RunningCommandStore {

    /**
     * The width of {@code command_id}. Each table declares its own column and each is compared with the
     * constant it names in {@code RowTextWidthInventoryTest}; this is not a second copy of the abort
     * inbox's bound, it is the same number because both columns hold the same kind of id.
     */
    int MAX_COMMAND_ID_CHARS = 64;

    /**
     * How long a row may survive without being named by a beat. A machine beats every fifteen seconds, so
     * anything older than this window has stopped being evidence rather than finished being reported.
     */
    Duration REPORT_KEEP = Duration.ofMinutes(15);

    /**
     * Makes the mirror say exactly what the machine just said, for that agent: the named ids are inserted or
     * refreshed, ids this agent used to report but did not name are dropped, and the rest of the table is
     * untouched.
     *
     * <p>One statement of "this is the set" rather than add-and-remove calls, because the report is a snapshot
     * and a partial application would leave a row claiming a process is running on a machine that has already
     * stopped saying so. An empty list is a real answer - the box is idle - and it clears that agent's rows.
     *
     * <p>{@code firstReportedAt} survives a refresh: the question an operator asks is how long this has been
     * going, and the beat interval would otherwise reset it every fifteen seconds.
     */
    void report(TenantId tenant, AgentId agent, List<String> commandIds, Instant at);

    /**
     * The mirror as it stands for one agent, oldest-reported first and capped - the same shape as
     * {@code TransferLedger#recent}: a bounded page for a list endpoint, not "everything this fleet ever said".
     */
    List<Running> list(TenantId tenant, AgentId agent, int limit);

    /**
     * Drops rows no beat has refreshed inside the window, fleet-wide. A machine that stopped beating has
     * stopped reporting, and rows that outlive its sessions would keep telling an operator it is busy.
     *
     * @return how many rows were dropped
     */
    int collect(Instant now, Duration keep);

    /**
     * One reported command. The two timestamps are the whole claim: when this id first appeared in a beat and
     * when a beat last named it.
     */
    record Running(TenantId tenant, AgentId agent, String commandId, Instant firstReportedAt, Instant reportedAt) {

        public Running {
            Objects.requireNonNull(tenant, "tenant");
            Objects.requireNonNull(agent, "agent");
            Objects.requireNonNull(commandId, "commandId");
            Objects.requireNonNull(firstReportedAt, "firstReportedAt");
            Objects.requireNonNull(reportedAt, "reportedAt");
        }
    }
}
