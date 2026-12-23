package com.lightningpom.core.enroll;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentPublicKeys;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import java.time.Instant;
import java.util.Optional;

/**
 * Turns one enrollment code into one enrolled agent.
 *
 * <p>Redeeming the code, storing the machine and appending the audit record form a single unit of
 * work. A crash after the code was consumed but before the agent existed would burn a credential
 * with nothing to show for it; a crash the other way round would leave an agent whose code could be
 * redeemed a second time.
 *
 * <p>The agent's name is taken from the code, never from what the connecting process claims: a
 * stolen or guessed code must not let its holder choose how the machine appears in the tenant.
 */
public final class RegisterAgentUseCase {

    public static final String ACTION = "agent.register";

    private final EnrollmentCodeStore codes;
    private final AgentStore agents;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public RegisterAgentUseCase(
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
    public Optional<AgentId> register(String enrollmentDigest, String publicKeyHex, String agentVersion, Instant now) {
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
            agents.save(
                    new AgentRecord(id, tenant, code.agentName(), canonicalPublicKey, agentVersion, now, now, null));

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
