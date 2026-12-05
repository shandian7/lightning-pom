package com.lightningpom.controlplane.ai;

import java.util.function.Consumer;

/** The outbound model hop. Every implementation must stream deltas before returning the full answer. */
public interface AiClient {

    /**
     * Calls one OpenAI-compatible {@code /chat/completions} endpoint and returns the concatenated answer.
     *
     * @param delta receives each text fragment as it arrives, in order; never the key or any metadata
     */
    String complete(
            String baseUrl, String apiKey, String model, String prompt, boolean structured, Consumer<String> delta);
}
