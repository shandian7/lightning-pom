package com.lightningpom.identity.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.script.ScriptKind;
import java.time.Instant;
import java.util.UUID;

/**
 * One stored script, as the asset-operations service reports it.
 *
 * <p>The record is the script library's row seen from outside the owning service: the same fields, in the
 * same order, and no more. The body is carried because the library is read by the monitoring role and a
 * script carries no secret by construction - injection happens at run time, from the credential envelope.
 */
public record ScriptRecord(
        UUID id,
        TenantId tenant,
        String name,
        String description,
        String body,
        String defaultArgs,
        Instant createdAt,
        String createdBy,
        Instant updatedAt,
        String updatedBy,
        ScriptKind kind) {}
