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
package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.EnrollmentRecord;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.enroll.EnrollmentCode;
import java.time.Duration;
import java.time.Instant;

/**
 * Mints a one-shot enrollment code for a named machine.
 *
 * <p>The first operator-initiated use case, and the shape every later one copies: it takes the
 * {@link Principal} as data rather than reading it from ambient request state, and it authorizes
 * before doing any work. An entry point cannot forget the check by forgetting an annotation, because
 * the method cannot be called without saying who is asking.
 */
public final class CreateEnrollmentCodeUseCase {

    public static final String ACTION = "enrollment.code.create";

    private final EnrollmentCodeStore codes;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public CreateEnrollmentCodeUseCase(EnrollmentCodeStore codes, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.codes = codes;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public EnrollmentCode create(Principal caller, String agentName, Duration ttl, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.CREATE_ENROLLMENT_CODE, caller.tenant());

        if (agentName.length() > AgentRecord.MAX_NAME_CHARS) {
            // The column is 64 and the refusal belongs here, where the operator can still fix it: the same
            // text goes into enrollment_code.agent_name now and into agent.name when the machine joins, and
            // MySQL answers an over-long one by refusing both rows while SQLite stores it whole.
            throw new IllegalArgumentException("an agent name has to be at most " + AgentRecord.MAX_NAME_CHARS
                    + " characters, got " + agentName.length());
        }

        TenantId tenant = caller.tenant();
        EnrollmentCode code = EnrollmentCode.issue(tenant, ttl, now);

        unitOfWork.run(() -> {
            codes.save(new EnrollmentRecord(code.digest(), tenant, agentName, caller.id(), code.expiresAt(), null));
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    ACTION,
                    AuditTargets.AGENT_NAME + agentName,
                    AuditDetails.of("expiresAt", code.expiresAt()),
                    now));
            return null;
        });

        return code;
    }
}
