package com.lightningpom.ai.core.kb;

import com.lightningpom.core.TenantId;

/**
 * The vector side of the knowledge base. Ingestion and every vector query go through this port, so the storage
 * adapter never has to know whether the deployment uses a hosted model or the offline hashing fallback.
 *
 * <p>The dimension is part of the contract: PostgreSQL stores {@code vector(256)} and the JSON dialects store the
 * same fixed-length array. An implementation that cannot honour {@link #dimensions()} must refuse the call rather
 * than write a vector the schema cannot rank.
 */
public interface KbEmbedder {

    int dimensions();

    /** Embeds one chunk or query for the tenant whose configuration decides the endpoint and the model. */
    float[] embed(TenantId tenant, String text);
}
