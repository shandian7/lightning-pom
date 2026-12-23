package com.lightningpom.core.build;

import com.lightningpom.core.TenantId;
import java.util.UUID;

/** Which build configuration this is: id, tenant, name, repository and branch. */
public record BuildConfigIdentity(UUID id, TenantId tenant, String name, UUID repositoryId, String branch) {}
