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
package com.lightningpom.platform.controlplane.security;

import com.lightningpom.core.identity.SessionAccountState;
import jakarta.servlet.http.HttpServletRequest;

/**
 * The request's copy of the one statement that says whether its session is live and what its account's two gates
 * want.
 *
 * <p>{@link OperatorSessionFilter} runs before the authorization decision, loads the state once and puts it here;
 * {@link PasswordRotationGuard} and {@link MfaEnrollmentGuard} are MVC interceptors that run after the security
 * chain in the same request and read it instead of asking the database a second and third time. The attribute is
 * server-side only — a client cannot set it — and it lives for exactly one request.
 *
 * <p>A missing attribute is not treated as "allowed": it means the filter did not run in this chain (a unit test,
 * a dispatch that skipped it), and the guards then take the live read they took before this class existed. That
 * fallback keeps the guards usable without a servlet chain while making the production path one read; it is not a
 * second source of truth, because the guards never read an attribute that the current request did not produce.
 */
public final class RequestAccountState {

    private static final String ATTRIBUTE = RequestAccountState.class.getName();

    private RequestAccountState() {}

    /** Hands the guards this request's answer. Called by the filter after it found a live session. */
    public static void attach(HttpServletRequest request, SessionAccountState state) {
        request.setAttribute(ATTRIBUTE, state);
    }

    /** This request's answer, or {@code null} when the filter did not produce one. */
    public static SessionAccountState find(HttpServletRequest request) {
        Object value = request.getAttribute(ATTRIBUTE);
        return value instanceof SessionAccountState state ? state : null;
    }
}
