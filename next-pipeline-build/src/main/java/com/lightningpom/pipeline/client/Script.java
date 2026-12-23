package com.lightningpom.pipeline.client;

import com.lightningpom.core.script.ScriptKind;
import java.util.UUID;

/**
 * The script facts the pipeline service reads about a stored script.
 *
 * <p>The script library belongs to the asset-operations service. This is the shape of it that crosses the
 * boundary: the identity of the script and the kind that says how its body is read. Nothing else about the
 * row - the body, the default arguments, the owner - is the pipeline service's business.
 */
public record Script(UUID id, ScriptKind kind) {}
