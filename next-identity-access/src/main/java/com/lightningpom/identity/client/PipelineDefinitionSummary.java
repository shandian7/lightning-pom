package com.lightningpom.identity.client;

import java.util.UUID;

/**
 * One pipeline definition, as the pipeline-build service reports it.
 *
 * <p>The identity service needs three things about a definition: whether it exists, what it is called, and
 * whether it is enabled. The stages belong to the service that owns them; a cross-tenant invite only has to
 * name the resource it carries.
 */
public record PipelineDefinitionSummary(UUID id, String name, boolean enabled) {}
