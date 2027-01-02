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
package com.lightningpom.audit.controlplane.controller;

import com.lightningpom.audit.core.geo.IpGeoService;
import com.lightningpom.audit.core.geo.IpGeoView;
import com.lightningpom.audit.core.usecase.ReadTenantTrailUseCase;
import com.lightningpom.audit.core.usecase.VerifyAuditChainUseCase;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditSourceIp;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ReadAuditAnchorHealthUseCase;
import com.lightningpom.core.usecase.ReadAuditChainUseCase;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The audit trail, with the hashes still in the response.
 *
 * <p>A caller can recompute the chain from what this returns without trusting the server to have
 * checked it, which is the whole point of storing hashes in the first place: verification is supposed
 * to be possible for someone who does not control the database.
 */
@RestController
@RequestMapping("/api/v1/audit")
public class AuditController {

    private final ReadAuditChainUseCase readChain;
    private final ReadTenantTrailUseCase readTrail;
    private final VerifyAuditChainUseCase verifyChain;
    private final ReadAuditAnchorHealthUseCase anchorHealth;
    private final IpGeoService geo;

    public AuditController(
            ReadAuditChainUseCase readChain,
            ReadTenantTrailUseCase readTrail,
            VerifyAuditChainUseCase verifyChain,
            ReadAuditAnchorHealthUseCase anchorHealth,
            IpGeoService geo) {
        this.readChain = readChain;
        this.readTrail = readTrail;
        this.verifyChain = verifyChain;
        this.anchorHealth = anchorHealth;
        this.geo = geo;
    }

    /**
     * One row's view: the recorded fields plus the source address read out of the detail and the place
     * class derived from it at read time. Nothing here is stored or hashed, so a newer dataset re-labels
     * every earlier row without touching the chain.
     */
    private AuditEntry entryView(AuditChainEntry entry) {
        String sourceIp = AuditSourceIp.fromDetail(entry.event().detail()).orElse(null);
        return AuditEntry.of(entry, sourceIp, geo.resolve(sourceIp));
    }

    @GetMapping
    public AuditPage read(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(defaultValue = "0") long afterSeq,
            @RequestParam(defaultValue = "100") int limit) {
        ReadAuditChainUseCase.AuditReading reading = readChain.read(caller, caller.tenant(), afterSeq, limit);

        return new AuditPage(
                reading.entries().stream().map(this::entryView).toList(),
                reading.intact(),
                reading.brokenAtSeq(),
                reading.possiblyMore());
    }

    /**
     * The tenant's newest events across every service, ordered by occurrence time.
     *
     * <p>There is no global sequence number any more, so this is a trajectory rather than a chain: each
     * entry carries the service whose chain it came from and its own per-service sequence. Integrity is
     * not asserted here - {@code /health} verifies each service chain and reports the verdict.
     */
    @GetMapping("/trail")
    public AuditTrailPage trail(
            @AuthenticationPrincipal Principal caller, @RequestParam(defaultValue = "100") int limit) {
        ReadTenantTrailUseCase.TrailReading reading = readTrail.read(caller, caller.tenant(), limit);
        return new AuditTrailPage(
                reading.entries().stream().map(this::entryView).toList());
    }

    /**
     * Whole-chain verification. {@code complete=false} means the walk stopped at its cap, so a caller
     * reading this endpoint can tell "verified and intact" apart from "verified as far as we got".
     */
    /**
     * Whole-chain verification, and the anchor verdict that settles what a chain walk cannot.
     *
     * <p>The two answers are both here because they answer different questions. The chain walk says whether
     * every link still verifies against its predecessor, which a rewrite that recomputes every hash after the
     * edit passes. The anchor verdict says whether the chain still matches a witness taken outside the
     * database, and it carries its age because a comparison made last week says what was true last week.
     *
     * <p>Neither field is optional. An endpoint that reported only the chain would answer "intact" for a
     * history that was rewritten from the database alone, and that is the answer that costs an operator a
     * breach.
     */
    @GetMapping("/health")
    public AuditHealth health(@AuthenticationPrincipal Principal caller) {
        VerifyAuditChainUseCase.AuditHealth health = verifyChain.verify(caller, caller.tenant());
        ReadAuditAnchorHealthUseCase.AnchorHealth anchor = anchorHealth.read(caller, caller.tenant());

        return new AuditHealth(
                health.events(),
                health.intact(),
                health.brokenAtSeq(),
                health.complete(),
                anchor.kind().name(),
                anchor.anchoredSeq(),
                anchor.headSeq(),
                anchor.observedAtEpochMillis(),
                anchor.ageMillis(),
                anchor.stale(),
                anchor.problem());
    }

    /**
     * The newest events in the tenant the caller stands in, newest first, in one request.
     *
     * <p>{@code GET /api/v1/audit} starts at {@code seq} 1 and only walks forward, so asking it for the last
     * page costs one round trip per page before it — on a tenant with a long chain that is not an endpoint an
     * operator can use to answer "who did I suspend". The cursor here points backwards: pass the oldest
     * {@code seq} of the page you are holding to get the page before it, and leave {@code beforeSeq} out to
     * start at the newest record there is.
     */
    @GetMapping("/tail")
    public AuditTailPage tail(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(defaultValue = Long.MAX_VALUE + "") long beforeSeq,
            @RequestParam(defaultValue = "100") int limit) {
        ReadAuditChainUseCase.AuditTail reading = readChain.tail(caller, caller.tenant(), beforeSeq, limit);

        return new AuditTailPage(
                reading.entries().stream().map(this::entryView).toList(),
                reading.intact(),
                reading.brokenAtSeq(),
                reading.hasOlder());
    }

    public record AuditTailPage(List<AuditEntry> entries, boolean intact, Long brokenAtSeq, boolean hasOlder) {}

    /**
     * @param anchorVerdict what the newest anchor comparison found: INTACT, CONTRADICTED, UNANCHORED, DISABLED
     *     or UNCOMPARED - five different facts, none of which is another's "intact"
     * @param anchorAgeMillis how old that comparison is, null when there has been none
     * @param anchorStale whether that comparison has aged past what this deployment treats as current
     */
    public record AuditHealth(
            long events,
            boolean intact,
            Long brokenAtSeq,
            boolean complete,
            String anchorVerdict,
            long anchorAnchoredSeq,
            long anchorHeadSeq,
            Long anchorObservedAtEpochMillis,
            Long anchorAgeMillis,
            boolean anchorStale,
            String anchorProblem) {}

    public record AuditPage(List<AuditEntry> entries, boolean intact, Long brokenAtSeq, boolean possiblyMore) {}

    public record AuditTrailPage(List<AuditEntry> entries) {}

    public record AuditEntry(
            long seq,
            String service,
            String id,
            long occurredAtEpochMillis,
            String actor,
            String action,
            String target,
            String detail,
            String hash,
            String prevHash,
            String sourceIp,
            String ipScope,
            String ipLocation) {

        static AuditEntry of(AuditChainEntry entry, String sourceIp, IpGeoView geo) {
            return new AuditEntry(
                    entry.seq(),
                    entry.service(),
                    entry.event().id().toString(),
                    entry.event().occurredAt().toEpochMilli(),
                    entry.event().actor(),
                    entry.event().action(),
                    entry.event().target(),
                    entry.event().detail(),
                    entry.hash(),
                    entry.prevHash(),
                    sourceIp,
                    geo.scope().name(),
                    geo.location());
        }
    }
}
