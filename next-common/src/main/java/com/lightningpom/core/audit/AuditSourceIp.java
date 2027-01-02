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
package com.lightningpom.core.audit;

import java.util.Optional;

/**
 * Reads the source address back out of an audit detail.
 *
 * <p>The address is not a column of its own: it has always been a {@code source=}/{@code clientIp=} pair
 * inside {@code detail}, and the chain hash covers detail as written. Deriving the address at read time
 * keeps historical rows unchanged and keeps verification working; the two keys are the only ones this
 * reader trusts, and a detail that carries neither simply has no address.
 */
public final class AuditSourceIp {

    private static final String[] KEYS = {"source=", "clientIp="};

    private AuditSourceIp() {}

    /** The recorded address, or empty when the detail carries none. */
    public static Optional<String> fromDetail(String detail) {
        if (detail == null || detail.isBlank()) {
            return Optional.empty();
        }
        for (String token : detail.split(" ")) {
            for (String key : KEYS) {
                if (token.startsWith(key)) {
                    String value = token.substring(key.length()).trim();
                    if (!value.isEmpty()) {
                        return Optional.of(value);
                    }
                }
            }
        }
        return Optional.empty();
    }
}
