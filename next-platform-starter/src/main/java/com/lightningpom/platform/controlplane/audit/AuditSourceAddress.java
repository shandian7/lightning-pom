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
package com.lightningpom.platform.controlplane.audit;

import java.util.Optional;
import java.util.concurrent.Callable;

/**
 * The peer address of the request currently being served, bound once at the edge and read when an audit
 * record is appended.
 *
 * <p>Operation events are recorded deep inside use cases that have no servlet request in hand. Rather than
 * threading an address through every signature, the web layer binds it here for the length of the request
 * (the same {@link ScopedValue} discipline {@code PermissionContext} uses) and the audit recorder adds it to
 * the detail as {@code source=<ip>} when the event does not already name a source. A job or scheduler that
 * appends outside any request sees nothing bound and records exactly what the use case wrote, as before.
 */
public final class AuditSourceAddress {

    private static final ScopedValue<String> CURRENT = ScopedValue.newInstance();

    private AuditSourceAddress() {}

    /** The bound address, or empty outside a request or when the address was blank. */
    public static Optional<String> current() {
        if (!CURRENT.isBound()) {
            return Optional.empty();
        }
        String value = CURRENT.get();
        return value == null || value.isBlank() ? Optional.empty() : Optional.of(value);
    }

    /** Runs {@code work} with {@code address} bound; propagates whatever the body throws. */
    public static <T> T callChecked(String address, Callable<T> work) throws Exception {
        if (address == null || address.isBlank()) {
            return work.call();
        }
        return ScopedValue.where(CURRENT, address).call(work::call);
    }

    /** Runs {@code work} with {@code address} bound and wraps a checked failure. */
    public static <T> T call(String address, Callable<T> work) {
        try {
            return callChecked(address, work);
        } catch (Exception failed) {
            if (failed instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("work bound to a request address failed", failed);
        }
    }

    /** Removes control characters and spaces so a recorded address stays one printable token. */
    public static String sanitize(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(Math.min(raw.length(), 64));
        for (int i = 0; i < raw.length() && out.length() < 64; i++) {
            char c = raw.charAt(i);
            if (c > 0x20 && c < 0x7f) {
                out.append(c);
            }
        }
        return out.toString();
    }
}
