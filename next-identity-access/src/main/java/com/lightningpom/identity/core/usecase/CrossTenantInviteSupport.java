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
package com.lightningpom.identity.core.usecase;

import com.lightningpom.core.invite.CrossTenantInvite.InviteType;
import com.lightningpom.core.pipeline.PipelineHookRateLimitException;
import com.lightningpom.core.security.Principal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;

/**
 * Token minting, token hashing and the fixed-window attempt counter shared by the invite routes. The
 * counting is deliberately instance-local and the plaintext exists only for the one response that
 * carries it; everything here is stateless apart from the window map the caller owns.
 */
final class CrossTenantInviteSupport {

    /**
     * Rate limits are in-memory fixed windows, one per user per tenant, counted on this instance. That is
     * deliberately weaker than a shared counter: a cluster should front this route with gateway rate
     * limiting before relying on it, and the contract asks for memory counting rather than a distributed
     * dependency. Ten a minute leaves room for a paste-and-retry loop while making a guessing client's
     * throughput negligible next to the 256-bit code space.
     */
    static final int MAX_ATTEMPTS_PER_MINUTE = 10;

    private static final long RATE_WINDOW_MILLIS = 60_000;

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final Base64.Encoder BASE64_URL = Base64.getUrlEncoder().withoutPadding();

    private CrossTenantInviteSupport() {}

    static String newToken(InviteType type) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String prefix = type == InviteType.GRANT ? "pgi_" : "tsi_";
        return prefix + BASE64_URL.encodeToString(bytes);
    }

    static String sha256Hex(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of()
                    .formatHex(digest.digest(token.getBytes(StandardCharsets.UTF_8)))
                    .toLowerCase(Locale.ROOT);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    /**
     * Fixed-window counting, keyed by tenant and user. The window object is mutated only under its own
     * monitor, so a burst from one account serialises while different accounts never contend.
     */
    static void allow(Map<String, Window> attempts, Principal caller, String what) {
        String key = caller.tenant().value() + ":" + caller.id();
        Window window = attempts.computeIfAbsent(key, _ -> new Window());
        long now = System.currentTimeMillis();
        synchronized (window) {
            if (now - window.startedAt >= RATE_WINDOW_MILLIS) {
                window.startedAt = now;
                window.count = 0;
            }
            if (window.count >= MAX_ATTEMPTS_PER_MINUTE) {
                // The one reused rate-limit refusal: 429 without adding an error code to the contract.
                throw new PipelineHookRateLimitException(
                        "too many invite-code " + what + " attempts; try again in a minute");
            }
            window.count++;
        }
    }

    static final class Window {
        private long startedAt = System.currentTimeMillis();
        private int count;
    }
}
