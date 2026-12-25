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
package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.observation.AuditAnchorVerdictStore;
import com.lightningpom.core.observation.AuditAnchorVerdictStore.Kind;
import com.lightningpom.core.observation.AuditAnchorVerdictStore.Verdict;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Reads the anchor comparison a tenant's chain was last judged by, and says how fresh that judgement is.
 *
 * <p>{@link VerifyAuditChainUseCase} answers whether every link in the chain still verifies against its
 * predecessor. That is a weaker question than an auditor asks, because a rewrite that recomputes every
 * hash after the edit passes it: the links are consistent, the history is not. The anchor is what settles
 * that - a head the database alone cannot restate - and the comparison against it is made by the anchoring
 * job and recorded by {@link AuditAnchorVerdictStore}. This is the read side of that record.
 *
 * <p><b>The freshness is part of the answer, not a detail of it.</b> A comparison made last week says
 * what was true last week. A deployment whose anchoring job has stopped reporting is not a deployment
 * whose audit trail is intact - it is a deployment that stopped looking, and an operator reading "intact"
 * off a stale verdict would be told the trail is fine by a comparison nobody has run since the rewrite.
 * So the answer carries the age of the judgement and whether it has gone past the point where it can still
 * be believed, and a stale verdict is never reported as a current one.
 *
 * <p>Disabled and never-compared are answers in their own right rather than a flavour of "intact": the
 * first says this deployment keeps no witness at all, and the second says nobody has looked at this
 * tenant yet. Neither is evidence that the trail is sound, and a deployment that reported either as
 * "intact" would be claiming a protection it does not have.
 */
public final class ReadAuditAnchorHealthUseCase {

    private final AuditAnchorVerdictStore verdicts;
    private final Clock clock;
    private final long staleAfterMillis;

    /**
     * @param verdicts the comparisons the anchoring job recorded
     * @param clock the one time source, so a test can place a verdict in the past
     * @param staleAfterMillis how old a comparison may be before its answer stops counting as current
     */
    public ReadAuditAnchorHealthUseCase(AuditAnchorVerdictStore verdicts, Clock clock, long staleAfterMillis) {
        if (staleAfterMillis <= 0) {
            throw new IllegalArgumentException("staleAfterMillis must be positive");
        }
        this.verdicts = verdicts;
        this.clock = clock;
        this.staleAfterMillis = staleAfterMillis;
    }

    /**
     * The anchor verdict for one tenant, with its age.
     *
     * @param caller the operator asking; reading the audit trail's integrity needs the same grant as
     *     reading the trail itself
     * @param tenant the tenant whose chain is being judged
     */
    public AnchorHealth read(Principal caller, TenantId tenant) {
        RoleBasedAuthorizer.require(caller, Action.READ_AUDIT, tenant);

        Verdict verdict = verdicts.latestVerdict(tenant).orElse(null);
        if (verdict == null) {
            return new AnchorHealth(
                    Kind.UNCOMPARED,
                    0,
                    0,
                    null,
                    null,
                    false,
                    "no anchor comparison has been recorded for this tenant in this instance yet");
        }
        Instant now = clock.instant();
        long ageMillis = Math.max(0, Duration.between(verdict.observedAt(), now).toMillis());
        boolean stale = ageMillis > staleAfterMillis;
        return new AnchorHealth(
                verdict.kind(),
                verdict.anchoredSeq(),
                verdict.headSeq(),
                verdict.observedAt().toEpochMilli(),
                ageMillis,
                stale,
                stale
                        ? "the last anchor comparison is "
                                + ageMillis
                                + "ms old, past the "
                                + staleAfterMillis
                                + "ms this deployment treats as current"
                        : verdict.problem());
    }

    /**
     * What the last comparison found, and how much that answer can still be trusted.
     *
     * @param kind what the comparison found
     * @param anchoredSeq the sequence the newest anchor witnessed
     * @param headSeq the sequence the chain ended at when the comparison ran
     * @param observedAtEpochMillis when the comparison ran, null when there was none
     * @param ageMillis how long ago that was, null when there was none
     * @param stale whether the answer has aged past what this deployment treats as current
     * @param problem what went wrong, null when the chain and the witness agree
     */
    public record AnchorHealth(
            Kind kind,
            long anchoredSeq,
            long headSeq,
            Long observedAtEpochMillis,
            Long ageMillis,
            boolean stale,
            String problem) {}
}
