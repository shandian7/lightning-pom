package com.lightningpom.protocol;

import java.util.Objects;

/** Frame 70: one definition upsert or delete. Delete carries no payload, only the identity/version. */
public record ServiceDefinitionFrame(
        String requestId, String serviceId, long version, boolean delete, ServiceDefinitionPayload definition) {

    private static final String UUID_SHAPE =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    public ServiceDefinitionFrame {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
        Objects.requireNonNull(serviceId, "serviceId");
        if (!serviceId.matches(UUID_SHAPE)) {
            throw new IllegalArgumentException("serviceId must be a UUID");
        }
        if (version < 1 || version > ServiceDefinitionPayload.MAX_VERSION) {
            throw new IllegalArgumentException("version must be positive");
        }
        if (delete) {
            if (definition != null) {
                throw new IllegalArgumentException("a delete frame carries no definition");
            }
        } else {
            if (definition == null) {
                throw new IllegalArgumentException("an upsert frame needs a definition");
            }
            if (!serviceId.equals(definition.serviceId()) || version != definition.version()) {
                throw new IllegalArgumentException("the outer identity must match the definition");
            }
        }
    }
}
