package com.lightningpom.core.service;

import com.lightningpom.core.TenantId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The runtime mirror rows. An upsert is keyed by (tenant, service); a report replaces the whole mirror row. */
public interface ServiceRuntimeStore {

    Optional<ServiceRuntime> find(TenantId tenant, UUID serviceId);

    /** The whole tenant's mirror, used by the bounded SERVICE_FAILED alert scan. */
    List<ServiceRuntime> list(TenantId tenant);

    void upsert(ServiceRuntime runtime);

    boolean delete(TenantId tenant, UUID serviceId);
}
