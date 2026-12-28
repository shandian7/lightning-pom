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
package com.lightningpom.identity.controlplane.security;

import com.lightningpom.core.TenantId;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

/**
 * A login attempt, plus the tenant the operator wants to work in.
 *
 * <p>Spring's own token has no room for a tenant, and one login name can belong to several tenants:
 * the choice has to travel with the credentials rather than be guessed afterwards. A null tenant means
 * "the only one there is", which is what a standalone delivery always resolves to.
 *
 * <p>The password is a {@code char[]} rather than a String all the way from the request body, so the
 * controller can wipe it once the verifier has been computed.
 */
public final class OperatorLoginToken extends UsernamePasswordAuthenticationToken {

    private static final long serialVersionUID = 1L;

    private final String loginName;
    private final char[] password;
    private final TenantId tenant;
    private final String sourceAddress;
    private final String code;

    public OperatorLoginToken(String loginName, char[] password, TenantId tenant, String sourceAddress) {
        this(loginName, password, tenant, sourceAddress, null);
    }

    public OperatorLoginToken(String loginName, char[] password, TenantId tenant, String sourceAddress, String code) {
        super(loginName, password);
        this.loginName = loginName;
        this.password = password;
        this.tenant = tenant;
        this.sourceAddress = sourceAddress;
        this.code = code;
    }

    public String loginName() {
        return loginName;
    }

    public char[] password() {
        return password;
    }

    public TenantId tenant() {
        return tenant;
    }

    /**
     * The peer address as the container saw it, not as {@code X-Forwarded-For} claimed: trusting a
     * header a client controls would let one attempt choose which bucket it is counted against.
     */
    public String sourceAddress() {
        return sourceAddress;
    }

    /** The second factor when the browser submits it on the same request; null on the first attempt. */
    public String code() {
        return code;
    }
}
