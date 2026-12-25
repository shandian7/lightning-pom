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
package com.lightningpom.audit.controlplane.config;

import com.lightningpom.controlplane.application.UsageStatsService;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditAnchorKeeper;
import com.lightningpom.core.audit.AuditAnchorSink;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.observation.AuditAnchorVerdictStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.ExpiredInstructionCounter;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.system.UsageStatsStore;
import com.lightningpom.core.usecase.ReadAuditAnchorHealthUseCase;
import com.lightningpom.core.usecase.ReadAuditChainUseCase;
import com.lightningpom.core.usecase.ReadOpsSummaryUseCase;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

@Configuration(proxyBeanMethods = false)
public class AuditConfiguration {

    @Bean
    ReadAuditChainUseCase readAuditChainUseCase(AuditRecorder audit) {
        return new ReadAuditChainUseCase(audit);
    }

    /**
     * One counter for the whole instance: the dispatch use case ticks it when bookkeeping rolls back, and
     * the operations page reads the same object. Two beans would report a gap nobody can see.
     */
    @Bean
    AuditGapCounter auditGapCounter() {
        return new AuditGapCounter();
    }

    /**
     * The cluster's explicit decision about anchoring.
     *
     * <p>A single-instance deployment may leave anchoring off and still know what it has: one process, one
     * database, one place the answer would have to be hidden. A cluster is a different shape, because the
     * witness lives beside one instance's database while a reader may ask any of them, and a deployment where
     * half the instances anchor and half do not reports a trail that is intact on Tuesday and unwitnessed on
     * Wednesday.
     *
     * <p>So a cluster has to say what it is doing: point at a directory every instance shares, or say out
     * loud that this deployment keeps no witnesses. Saying nothing is not an option there, because the
     * alternative is a feature with only two states - off, and on in a way nobody can tell apart from off.
     */
    @Bean
    AuditAnchoringDecision auditAnchoringDecision(
            Environment environment,
            @Value("${lightningpom.audit.anchor-directory:}") String directory,
            @Value("${lightningpom.audit.anchoring:}") String decision) {
        boolean cluster = environment.acceptsProfiles(Profiles.of("cluster"));
        String chosen = decision == null ? "" : decision.strip();
        if (chosen.isEmpty()) {
            if (cluster) {
                throw new IllegalStateException("a cluster deployment must decide about audit anchoring: set"
                        + " lightningpom.audit.anchor-directory to a directory every instance shares, or set"
                        + " lightningpom.audit.anchoring=explicitly-disabled to say that this deployment"
                        + " keeps no outside witnesses");
            }
            return new AuditAnchoringDecision(false, false);
        }
        if ("explicitly-disabled".equals(chosen)) {
            return new AuditAnchoringDecision(false, true);
        }
        if ("enabled".equals(chosen)) {
            if (directory == null || directory.isBlank()) {
                throw new IllegalStateException(
                        "lightningpom.audit.anchoring=enabled needs a lightningpom.audit.anchor-directory to write to");
            }
            return new AuditAnchoringDecision(true, true);
        }
        throw new IllegalStateException(
                "lightningpom.audit.anchoring must be 'enabled' or 'explicitly-disabled', got '" + chosen + "'");
    }

    /**
     * What this deployment decided about anchoring, and whether it said so out loud.
     *
     * @param enabled whether witnesses are kept
     * @param decided whether the deployment stated the decision rather than leaving it to default
     */
    public record AuditAnchoringDecision(boolean enabled, boolean decided) {}

    @Bean
    AuditAnchorKeeper auditAnchorKeeper(AuditRecorder audit, AuditAnchorSink anchors) {
        return new AuditAnchorKeeper(audit, anchors);
    }

    /**
     * The newest comparison this instance made, kept until somebody asks for it.
     *
     * <p>It lives in memory because it is a fact about this process's last look, not about the database: a
     * process that restarts has no verdict until the anchoring job runs again, and every reading carries the
     * instant it was taken so a reader can tell a fresh answer from a forgotten one.
     */
    @Bean
    AuditAnchorVerdictStore auditAnchorVerdictStore() {
        return new AuditAnchorVerdictStore();
    }

    /**
     * The read side of that record.
     *
     * <p>The staleness bound defaults to three scan intervals, so a verdict stays current for two missed
     * passes and is reported as stale on the third. The bound is a number a deployment can tighten, because
     * "how old may an answer be before I stop believing it" is a question an auditor asks and the platform
     * cannot answer for them.
     */
    @Bean
    ReadAuditAnchorHealthUseCase readAuditAnchorHealthUseCase(
            AuditAnchorVerdictStore verdicts,
            Clock clock,
            @Value("${lightningpom.audit.anchor-stale-millis:2700000}") long staleAfterMillis) {
        return new ReadAuditAnchorHealthUseCase(verdicts, clock, staleAfterMillis);
    }

    /**
     * The platform's own state as one read. It composes three ports that already exist and adds no fact to
     * any of them, which is the point: the numbers were only ever reachable one at a time.
     */
    @Bean
    UsageStatsService usageStatsService(UsageStatsStore store) {
        return new UsageStatsService(store);
    }

    @Bean
    ReadOpsSummaryUseCase readOpsSummaryUseCase(
            UserStore users,
            AgentStore agents,
            TransferLedger ledger,
            ExpiredInstructionCounter expiredInstructions,
            AuditGapCounter auditGaps) {
        return new ReadOpsSummaryUseCase(users, agents, ledger, expiredInstructions, auditGaps);
    }
}
