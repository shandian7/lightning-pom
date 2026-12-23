package com.lightningpom.identity.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The pipeline domain, as the pipeline-build service owns it.
 *
 * <p>The identity service reaches into the pipeline domain for exactly one reason: a cross-tenant invite
 * names a definition or a template, and redeeming it files a grant. Those are questions the owning service
 * answers - the stages, the portability rules and the serialized size are its own, and asking is both
 * smaller and more honest than re-deriving them here.
 */
public interface PipelineClient {

    /** One definition, or nothing when this tenant has no such id. */
    Optional<PipelineDefinitionSummary> findDefinition(UUID tenantId, UUID definitionId);

    /** One template, or nothing when this tenant has no such id. */
    Optional<PipelineTemplateSummary> findTemplate(UUID tenantId, UUID templateId);

    /**
     * Refuses a template that may not cross a tenant boundary.
     *
     * <p>The rules are the owning service's: they are about stage shapes this service does not read.
     */
    void requirePortableTemplate(UUID tenantId, UUID templateId);

    /** The serialized size of a template's stages, for the size ceiling a share invite carries. */
    int portableTemplateSizeBytes(UUID tenantId, UUID templateId);

    /** Mints one half of a grant and answers with the row the owning service filed. */
    PipelineGrant createGrant(Principal caller, TenantId tenant, PipelineGrantRequest request, Instant now);

    /**
     * Revokes one grant in the owning service: the compensating action when a redemption that already
     * filed its grant cannot finish consuming the invite code.
     */
    void revokeGrant(Principal caller, TenantId tenant, UUID grantId, Instant now);
}
