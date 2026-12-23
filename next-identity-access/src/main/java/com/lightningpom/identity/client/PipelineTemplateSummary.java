package com.lightningpom.identity.client;

import java.util.UUID;

/**
 * One pipeline template, as the pipeline-build service reports it.
 *
 * <p>Like the definition, only the identity service's own three questions are answered here: the id, the
 * name, and whether the template may cross a tenant boundary at all. That last answer is the service's to
 * give - it owns the stage shapes - so the port asks rather than re-derives.
 */
public record PipelineTemplateSummary(UUID id, String name) {}
