/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.ai.core.kb;

import com.lightningpom.core.TenantId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.Map;

/**
 * The deterministic offline embedder used by tests and the retrieval benchmark. It is a 256-bucket hashed bag of
 * words: no network, no key, and the same vector for the same text on every machine.
 *
 * <p>Production wires {@code OpenAiCompatibleKbEmbedder} instead. This class stays because the in-process ranker
 * tests and the benchmark need a reproducible vector source that does not call a model.
 */
public final class KbHashingEmbedder implements KbEmbedder {

    public static final int DIMENSIONS = KbEmbedding.DIMENSIONS;

    @Override
    public int dimensions() {
        return DIMENSIONS;
    }

    @Override
    public float[] embed(TenantId tenant, String text) {
        float[] vector = new float[DIMENSIONS];
        Map<String, Integer> counts = new HashMap<>();
        for (String token : KbEmbedding.tokens(text)) {
            counts.merge(token, 1, Integer::sum);
        }
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            int hash = hash(entry.getKey());
            int bucket = Math.floorMod(hash, DIMENSIONS);
            float sign = (hash & 1) == 0 ? 1f : -1f;
            vector[bucket] += sign * (1f + (float) Math.log(entry.getValue()));
        }
        normalize(vector);
        return vector;
    }

    private static int hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return ((digest[0] & 0xff) << 24)
                    | ((digest[1] & 0xff) << 16)
                    | ((digest[2] & 0xff) << 8)
                    | (digest[3] & 0xff);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is not available", failure);
        }
    }

    private static void normalize(float[] vector) {
        double norm = 0;
        for (float value : vector) {
            norm += value * value;
        }
        if (norm == 0) {
            return;
        }
        float scale = (float) (1 / Math.sqrt(norm));
        for (int i = 0; i < vector.length; i++) {
            vector[i] *= scale;
        }
    }
}
