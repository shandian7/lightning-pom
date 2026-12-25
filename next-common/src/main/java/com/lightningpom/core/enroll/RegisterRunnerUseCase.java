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
package com.lightningpom.core.enroll;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentPublicKeys;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import java.time.Instant;
import java.util.Optional;

/**
 * Turns one enrollment code into one enrolled build runner.
 *
 * <p>The same shape as {@link RegisterAgentUseCase} with one deliberate difference: the row's kind is
 * RUNNER, so the machine joins the build domain's roster rather than the dispatchable fleet. Redeeming the
 * code, storing the row and appending the audit record stay one unit of work for the same reason - a crash
 * halfway must not burn a credential with nothing to show for it.
 */
public final class RegisterRunnerUseCase {

    public static final String ACTION = "build.runner.register";

    private final EnrollmentCodeStore codes;
    private final AgentStore agents;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public RegisterRunnerUseCase(
            EnrollmentCodeStore codes, AgentStore agents, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.codes = codes;
        this.agents = agents;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    /**
     * @param enrollmentDigest digest of the presented code; computing it is the caller's job because
     *                         the credential module sits above this one
     * @return empty when the code is unknown, expired, or already redeemed
     */
    public Optional<AgentId> register(String enrollmentDigest, String publicKeyHex, String runnerVersion, Instant now) {
        String canonicalPublicKey = AgentPublicKeys.parse(publicKeyHex);
        return unitOfWork.run(() -> {
            Optional<EnrollmentRecord> redeemed = codes.redeem(enrollmentDigest, now);
            if (redeemed.isEmpty()) {
                return Optional.<AgentId>empty();
            }

            EnrollmentRecord code = redeemed.get();
            // The tenant is read out of the code, never taken from the caller: this is the request that arrives
            // before anybody has been authenticated, and the code is its only credential.
            TenantId tenant = code.tenant();
            AgentId id = AgentId.random();
            agents.save(new AgentRecord(
                    id,
                    tenant,
                    code.agentName(),
                    canonicalPublicKey,
                    runnerVersion,
                    now,
                    now,
                    null,
                    SubjectKind.RUNNER));

            audit.append(AuditEvent.of(
                    tenant,
                    "enrollment:" + code.createdBy(),
                    ACTION,
                    AuditTargets.AGENT + id,
                    AuditDetails.of("name", code.agentName(), "digest", enrollmentDigest),
                    now));

            return Optional.of(id);
        });
    }
}
