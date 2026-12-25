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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.observation.MetricStep;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.observability.core.observation.AgentMetricKind;
import com.lightningpom.observability.core.observation.MetricPoint;
import com.lightningpom.observability.core.port.MetricHistoryStore;
import com.lightningpom.protocol.NodeMetrics;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReadMetricHistoryUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final TenantId OTHER = new TenantId(UUID.randomUUID());
    private static final AgentId AGENT = AgentId.random();
    private static final Instant NOW = Instant.parse("2026-11-17T09:00:00Z");
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));

    @Test
    void theWindowAndAgentAreCarriedIntoTheAnswer() {
        Fixture fixture = new Fixture();
        fixture.points = List.of(point(NOW.minusSeconds(60)));

        ReadMetricHistoryUseCase.History history = fixture.useCase()
                .read(OBSERVER, TENANT, AGENT, NOW.minus(Duration.ofHours(1)), NOW, MetricStep.FIVE_MINUTES, NOW);

        assertEquals(AGENT, history.agentId());
        assertEquals("5m", history.step());
        assertEquals(1, history.points().size());
        assertEquals(ReadMetricHistoryUseCase.MAX_POINTS + 2, fixture.requestedLimit);
    }

    @Test
    void anAgentOfAnotherTenantAnswersTheSameNotFoundAsAnUnknownOne() {
        Fixture fixture = new Fixture();
        fixture.agentTenant = OTHER;

        assertThrows(
                AgentNotFoundException.class,
                () -> fixture.useCase()
                        .read(
                                OBSERVER,
                                TENANT,
                                AGENT,
                                NOW.minus(Duration.ofHours(1)),
                                NOW,
                                MetricStep.FIVE_MINUTES,
                                NOW));
    }

    @Test
    void theWindowRulesAreReportedAsBadRequests() {
        Fixture fixture = new Fixture();
        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.useCase()
                        .read(
                                OBSERVER,
                                TENANT,
                                AGENT,
                                NOW.minus(Duration.ofDays(8)),
                                NOW,
                                MetricStep.FIVE_MINUTES,
                                NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.useCase()
                        .read(OBSERVER, TENANT, AGENT, NOW.minus(Duration.ofHours(25)), NOW, MetricStep.RAW, NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.useCase()
                        .read(OBSERVER, TENANT, AGENT, NOW.minus(Duration.ofDays(2)), NOW, MetricStep.RAW, NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.useCase().read(OBSERVER, TENANT, AGENT, NOW, NOW, MetricStep.FIVE_MINUTES, NOW));
    }

    @Test
    void aWindowExactlyOneRetentionPeriodLongIsAnsweredWhenTheServerClockHasMovedOn() {
        Fixture fixture = new Fixture();
        // The console builds [now - window, now]; by the time the read runs this machine's now has moved
        // on, which is what used to refuse a perfectly valid week (or day) as "outside the retention".
        Instant generatedAt = NOW;
        Instant processedAt = NOW.plusSeconds(2);

        ReadMetricHistoryUseCase.History rollups = fixture.useCase()
                .read(
                        OBSERVER,
                        TENANT,
                        AGENT,
                        generatedAt.minus(Duration.ofDays(7)),
                        generatedAt,
                        MetricStep.FIVE_MINUTES,
                        processedAt);

        assertEquals("5m", rollups.step());
        assertEquals(AGENT, rollups.agentId());

        ReadMetricHistoryUseCase.History raw = fixture.useCase()
                .read(
                        OBSERVER,
                        TENANT,
                        AGENT,
                        generatedAt.minus(Duration.ofHours(24)),
                        generatedAt,
                        MetricStep.RAW,
                        processedAt);

        assertEquals("raw", raw.step());
    }

    @Test
    void aWindowWhollyOlderThanTheRetentionIsStillRefused() {
        Fixture fixture = new Fixture();
        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.useCase()
                        .read(
                                OBSERVER,
                                TENANT,
                                AGENT,
                                NOW.minus(Duration.ofDays(7)).minusSeconds(2),
                                NOW.minus(Duration.ofDays(7)).minusSeconds(1),
                                MetricStep.FIVE_MINUTES,
                                NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.useCase()
                        .read(
                                OBSERVER,
                                TENANT,
                                AGENT,
                                NOW.minus(Duration.ofHours(24)).minusSeconds(2),
                                NOW.minus(Duration.ofHours(24)).minusSeconds(1),
                                MetricStep.RAW,
                                NOW));
    }

    @Test
    void morePointsThanTheBudgetIsRefusedRatherThanTruncated() {
        Fixture fixture = new Fixture();
        fixture.points = new ArrayList<>();
        for (int index = 0; index <= ReadMetricHistoryUseCase.MAX_POINTS; index++) {
            fixture.points.add(point(NOW.minusSeconds(index)));
        }

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> fixture.useCase()
                        .read(
                                OBSERVER,
                                TENANT,
                                AGENT,
                                NOW.minus(Duration.ofDays(7)),
                                NOW,
                                MetricStep.FIVE_MINUTES,
                                NOW));
        assertTrue(refused.getMessage().contains("budget"), refused.getMessage());
    }

    private static MetricPoint point(Instant at) {
        return new MetricPoint(
                at.toEpochMilli(), List.of(new MetricPoint.MetricValue(AgentMetricKind.CPU, 1, 1, 1, 1)));
    }

    private static final class Fixture {
        TenantId agentTenant = TENANT;
        List<MetricPoint> points = List.of();
        int requestedLimit;

        ReadMetricHistoryUseCase useCase() {
            AgentRecord agent =
                    new AgentRecord(AGENT, agentTenant, "box-1", "00", "1.0", NOW, NOW, null, SubjectKind.AGENT);
            AgentStore agents = new AgentStore() {
                @Override
                public void save(AgentRecord record) {}

                @Override
                public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
                    return tenant.equals(agentTenant) && id.equals(AGENT) ? Optional.of(agent) : Optional.empty();
                }

                @Override
                public Optional<AgentRecord> findByName(TenantId tenant, String name) {
                    return Optional.empty();
                }

                @Override
                public List<AgentRecord> list(TenantId tenant) {
                    return List.of();
                }

                @Override
                public List<AgentRecord> listRunners(TenantId tenant) {
                    return List.of();
                }

                @Override
                public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {}

                @Override
                public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {}

                @Override
                public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {}

                @Override
                public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
                    return false;
                }

                @Override
                public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
                    return Optional.empty();
                }
            };
            MetricHistoryStore history = new MetricHistoryStore() {
                @Override
                public void appendSample(TenantId tenant, AgentId id, NodeMetrics sample) {}

                @Override
                public List<MetricPoint> samples(TenantId tenant, AgentId id, Instant from, Instant to, int limit) {
                    requestedLimit = limit;
                    return points;
                }

                @Override
                public List<MetricPoint> rollups(TenantId tenant, AgentId id, Instant from, Instant to, int limit) {
                    requestedLimit = limit;
                    return points;
                }

                @Override
                public boolean claimCleanup(String owner, Instant now, Instant leaseUntil, Instant dueBefore) {
                    return false;
                }

                @Override
                public int deleteRawBefore(Instant cutoff) {
                    return 0;
                }

                @Override
                public int deleteRollupBefore(Instant cutoff) {
                    return 0;
                }

                @Override
                public boolean finishCleanup(String owner, Instant finishedAt) {
                    return false;
                }
            };
            return new ReadMetricHistoryUseCase(agents, history);
        }
    }
}
