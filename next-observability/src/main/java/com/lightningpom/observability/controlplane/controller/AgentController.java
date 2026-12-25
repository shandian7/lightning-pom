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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.observation.MetricStep;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Digests;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ListAgentsUseCase;
import com.lightningpom.core.usecase.RevokeAgentUseCase;
import com.lightningpom.observability.core.observation.MetricPoint;
import com.lightningpom.observability.core.usecase.ReadMetricHistoryUseCase;
import com.lightningpom.platform.controlplane.controller.ViewTimes;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The fleet: what is enrolled, when it last spoke, and what stops it.
 *
 * <p>Revocation is a DELETE that returns the row rather than a 204, because the timestamp it produced
 * is the answer the operator needs: an agent that is already revoked looks the same as one that was
 * revoked a second ago, and only {@code revokedAt} says which. The list is always scoped to the caller's
 * tenant; there is no tenant parameter to widen it.
 */
@RestController
@RequestMapping("/api/v1/agents")
public class AgentController {

    private final ListAgentsUseCase listAgents;
    private final RevokeAgentUseCase revokeAgent;
    private final ReadMetricHistoryUseCase metricHistory;
    private final Clock clock;

    /** Empty when the deployment does not pin an agent build; then every row reads as matching. */
    @Value("${lightningpom.agent.expected-version:}")
    private String expectedAgentVersion = "";

    public AgentController(
            ListAgentsUseCase listAgents,
            RevokeAgentUseCase revokeAgent,
            ReadMetricHistoryUseCase metricHistory,
            Clock clock) {
        this.listAgents = listAgents;
        this.revokeAgent = revokeAgent;
        this.metricHistory = metricHistory;
        this.clock = clock;
    }

    @GetMapping
    public PageResult<AgentView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size,
            @RequestParam(name = "q", required = false) String query) {
        return listAgents
                .page(caller, caller.tenant(), query, PageRequest.of(current, size))
                .map(agent -> AgentView.of(agent, expectedAgentVersion));
    }

    /**
     * One machine's metric history. The window is epoch milliseconds and both ends are inclusive; the tenant
     * comes from the session, and an id from another tenant answers the same 404 as an unknown one.
     *
     * <p>{@code step=5m} is the default because it is the view a person reads; {@code step=raw} is the
     * 24-hour diagnostic view. The use case owns the window and point-count rules, not this adapter.
     */
    @GetMapping("/{agentId}/metrics/history")
    public MetricHistoryView history(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @RequestParam(name = "from") long from,
            @RequestParam(name = "to") long to,
            @RequestParam(name = "step", required = false, defaultValue = "5m") String step) {
        ReadMetricHistoryUseCase.History history = metricHistory.read(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                Instant.ofEpochMilli(from),
                Instant.ofEpochMilli(to),
                MetricStep.parse(step),
                clock.instant());
        return MetricHistoryView.of(history);
    }

    @DeleteMapping("/{agentId}")
    public AgentView revoke(@AuthenticationPrincipal Principal caller, @PathVariable String agentId) {
        AgentRecord agent = revokeAgent.revoke(caller, caller.tenant(), AgentId.parse(agentId), clock.instant());
        return AgentView.of(agent, expectedAgentVersion);
    }

    /**
     * The machine's public key is the identity it authenticates with, and nobody reading the fleet needs the
     * whole value: the one thing an operator does with it out of band - compare a key - is answered by a
     * fingerprint. The digest is taken over the stored key text rather than over decoded key bytes on purpose:
     * {@code agent.public_key} is what the unique index and the handshake both compare, so the fingerprint names
     * exactly the value a re-enrolment would have to present, and a row whose key is not the hex the enrolment
     * route writes still gets an answer instead of turning the whole fleet list into a 500.
     *
     * <p>The format is the one the asset host-key fingerprints already use: the {@code SHA-256:} prefix followed
     * by the digest in unpadded Base64, so both surfaces read the same way.
     */
    static String fingerprintOf(String publicKey) {
        byte[] digest = Digests.sha256(publicKey.getBytes(StandardCharsets.UTF_8));
        return "SHA-256:" + Base64.getEncoder().withoutPadding().encodeToString(digest);
    }

    /** The wire shape of one history answer; the metric values are ordered by the core enum. */
    public record MetricHistoryView(
            String agentId, String step, long fromEpochMillis, long toEpochMillis, List<PointView> points) {

        static MetricHistoryView of(ReadMetricHistoryUseCase.History history) {
            return new MetricHistoryView(
                    history.agentId().toString(),
                    history.step(),
                    history.from().toEpochMilli(),
                    history.to().toEpochMilli(),
                    history.points().stream().map(PointView::of).toList());
        }

        public record PointView(long atEpochMillis, List<MetricView> metrics) {

            static PointView of(MetricPoint point) {
                return new PointView(
                        point.atEpochMillis(),
                        point.metrics().stream().map(MetricView::of).toList());
            }
        }

        public record MetricView(String metric, double avg, double max, double min, int sampleCount) {

            static MetricView of(MetricPoint.MetricValue value) {
                return new MetricView(
                        value.metric().name(), value.avg(), value.max(), value.min(), value.sampleCount());
            }
        }
    }

    public record AgentView(
            String id,
            String name,
            String publicKeyFingerprint,
            String agentVersion,
            long enrolledAtEpochMillis,
            Long lastSeenAtEpochMillis,
            Long revokedAtEpochMillis,
            boolean versionMatches) {

        static AgentView of(AgentRecord agent, String expectedVersion) {
            boolean matches = expectedVersion == null
                    || expectedVersion.isBlank()
                    || expectedVersion.equals(agent.agentVersion());
            return new AgentView(
                    agent.id().toString(),
                    agent.name(),
                    fingerprintOf(agent.publicKey()),
                    agent.agentVersion(),
                    agent.enrolledAt().toEpochMilli(),
                    ViewTimes.epochMilli(agent.lastSeenAt()),
                    ViewTimes.epochMilli(agent.revokedAt()),
                    matches);
        }
    }
}
