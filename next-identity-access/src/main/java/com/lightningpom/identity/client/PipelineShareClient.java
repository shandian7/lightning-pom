package com.lightningpom.identity.client;

import com.lightningpom.core.pipeline.PipelineTemplateShare;
import java.util.Optional;
import java.util.UUID;

/**
 * The template-share rows, as the pipeline-build service owns them.
 *
 * <p>Redeeming a cross-tenant invite asks the owning service whether a share already exists and how many
 * the template carries, then files the row there; identity never reads or writes the share table.
 */
public interface PipelineShareClient {

    /** The share for this owner tenant, template and grantee, when one exists. */
    Optional<PipelineTemplateShare> findByPair(UUID tenantId, UUID templateId, UUID granteeTenantId);

    /** How many non-revoked rows the template carries. */
    int countForTemplate(UUID tenantId, UUID templateId);

    /** Files one share row and answers with the stored row. */
    PipelineTemplateShare create(PipelineTemplateShare share);
}
