package com.lightningpom.observability.client;

import java.util.UUID;

/**
 * The build-configuration facts the observability service reads.
 *
 * <p>The build configurations belong to the pipeline-build service. An alert about a failing build only needs
 * to name the configuration it belongs to, so that is the whole of what crosses the boundary.
 */
public record BuildConfig(UUID id) {}
