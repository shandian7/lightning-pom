package com.lightningpom.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.AgentUpgradeRecord;
import com.lightningpom.core.agent.AgentUpgradeStatus;
import com.lightningpom.core.agent.AgentUpgradeStore;
import com.lightningpom.core.agent.AgentVersions;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.port.AgentUpgradePackageSource;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Checks a signed package before any byte moves (M15-10). */
public final class AgentUpgradePrecheckUseCase {

    public static final Action ACTION = Action.REVOKE_AGENT;
    public static final String VERB = "agent.upgrade.precheck";

    private final AgentStore agents;
    private final AgentUpgradeStore upgrades;
    private final AgentUpgradePackageSource packages;
    private final TenantStore tenants;
    private final PlatformAdminStore platformAdmins;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public AgentUpgradePrecheckUseCase(
            AgentStore agents,
            AgentUpgradeStore upgrades,
            AgentUpgradePackageSource packages,
            TenantStore tenants,
            PlatformAdminStore platformAdmins,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.agents = agents;
        this.upgrades = upgrades;
        this.packages = packages;
        this.tenants = tenants;
        this.platformAdmins = platformAdmins;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public AgentUpgradeRecord precheck(Principal caller, TenantId tenant, AgentId agentId, Instant now) {
        // The caller's own tenant answers first, so a tenant's drive behaves exactly as before the fleet
        // view existed. A miss opens the platform-admin gate BEFORE the tenant roster is swept: a caller who
        // is neither an owner here nor a platform administrator learns nothing about which ids exist. The
        // sweep itself is scoped reads, one per tenant, and the drive continues on the row's own tenant.
        AgentRecord agent = agents.findById(tenant, agentId).orElseGet(() -> {
            RoleBasedAuthorizer.requirePlatformAdmin(platformAdmins, caller);
            return resolveAcrossTenants(agentId);
        });
        TenantId agentTenant = agent.tenant();
        if (agentTenant.equals(tenant)) {
            RoleBasedAuthorizer.require(caller, ACTION, agentTenant);
        }
        String from = agent.agentVersion();
        if (from == null || from.isBlank()) {
            throw new IllegalArgumentException("the agent has not reported a version");
        }
        // The target version is the channel's newest agent release, read here rather than trusted from the
        // request: an operator is never asked which version to install.
        String toVersion = packages.version();
        // Both sides are checked before they are compared. A version this cannot read is a refusal with a
        // reason, not an exception that surfaces as a 500 - and the minimum version is read here too, so a
        // misconfigured gate refuses every precheck by name instead of breaking the endpoint.
        if (!AgentVersions.isValid(toVersion)) {
            throw new IllegalArgumentException("the target version is not a version: " + toVersion);
        }
        if (!AgentVersions.isValid(from)) {
            throw new IllegalArgumentException("the agent reported a version this platform cannot read: " + from);
        }
        if (packages.compareVersions(toVersion, from) <= 0) {
            throw new IllegalArgumentException("the package is not newer than the running agent");
        }
        String minimum = packages.minVersion();
        if (minimum != null && !minimum.isBlank()) {
            if (!AgentVersions.isValid(minimum)) {
                throw new IllegalArgumentException("the configured minimum version is not a version: " + minimum);
            }
            if (packages.compareVersions(toVersion, minimum) < 0) {
                throw new IllegalArgumentException("the package is below the configured minimum version");
            }
        }
        byte[] bytes;
        byte[] signature;
        try {
            bytes = packages.bytes();
            signature = packages.signature();
            if (!packages.verify(bytes, signature)) {
                throw new IllegalArgumentException("the package signature does not verify");
            }
        } catch (IllegalArgumentException refused) {
            throw refused;
        } catch (Exception failed) {
            throw new IllegalArgumentException("cannot read the signed package: " + failed.getMessage());
        }
        String id = UUID.randomUUID().toString();
        AgentUpgradeRecord record = new AgentUpgradeRecord(
                agentTenant,
                id,
                agentId,
                packages.packageName(),
                from,
                toVersion,
                packages.sha256Hex(bytes),
                AgentUpgradeStatus.PRECHECKED,
                "",
                null,
                null,
                caller.id(),
                now,
                now);
        unitOfWork.run(() -> {
            upgrades.create(record);
            audit.append(AuditEvent.of(
                    agentTenant, caller.id(), VERB, AuditTargets.AGENT + agentId, AuditDetails.of("upgrade", id), now));
            // The platform's own chain names the attempt rather than the machine, so an attempt can be
            // followed across tenants by its id alone.
            audit.append(AuditEvent.of(
                    TenantId.STANDALONE,
                    caller.id(),
                    VERB,
                    AuditTargets.SYSTEM_UPGRADE + id,
                    AuditDetails.of("upgrade", id, "agent", agentId.toString()),
                    now));
            return null;
        });
        return record;
    }

    private AgentRecord resolveAcrossTenants(AgentId agentId) {
        return FleetSweep.sweep(tenants)
                .map(tenant -> agents.findById(tenant, agentId))
                .flatMap(Optional::stream)
                .findFirst()
                .orElseThrow(() -> new AgentNotFoundException("no such agent"));
    }
}
