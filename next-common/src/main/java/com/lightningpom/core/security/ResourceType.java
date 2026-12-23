package com.lightningpom.core.security;

/** One kind of row a data scope can restrict. The owner column is what SELF means for that kind. */
public enum ResourceType {
    AGENT,
    ASSET,
    SCRIPT,
    BUILD_CONFIG,
    BUILD_RUN,
    TRANSFER,
    AUDIT_EVENT,
    MEMBERSHIP,
    SESSION,
    INVITATION,
    DOCKER_REGISTRY,
    GIT_REPOSITORY,
    USER_IDENTITY,
    TENANT;

    /**
     * Whether CUSTOM ids of this type are checked against a tenant-scoped directory at role-write time.
     * History and ephemeral rows are deliberately excluded: an id that no longer exists is not a foreign id.
     */
    public boolean hasDirectory() {
        return switch (this) {
            case AGENT, ASSET, SCRIPT, BUILD_CONFIG, DOCKER_REGISTRY, GIT_REPOSITORY, MEMBERSHIP, USER_IDENTITY -> true;
            case BUILD_RUN, TRANSFER, AUDIT_EVENT, SESSION, INVITATION, TENANT -> false;
        };
    }

    /** BUILD_RUN is derived from BUILD_CONFIG; it has no independent SELF rule. */
    public boolean supportsSelf() {
        return switch (this) {
            case SCRIPT, BUILD_CONFIG, DOCKER_REGISTRY, GIT_REPOSITORY, SESSION, USER_IDENTITY, MEMBERSHIP -> true;
            case AGENT, ASSET, BUILD_RUN, TRANSFER, AUDIT_EVENT, INVITATION, TENANT -> false;
        };
    }
}
