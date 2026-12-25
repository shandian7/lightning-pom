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
package com.lightningpom.identity.controlplane.controller;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.identity.core.identity.MfaStatus;
import java.util.List;

record PasswordChange(String current, String newPassword) {

    public PasswordChange {
        if (current == null || current.isBlank()) {
            throw new IllegalArgumentException("current is required: the change proves who is typing, "
                    + "not only that somebody logged in earlier");
        }
        if (newPassword == null || newPassword.isBlank()) {
            throw new IllegalArgumentException("newPassword is required");
        }
    }
}

record CsrfView(String token, String headerName, String parameterName) {}

record LoginRequest(String loginName, char[] password, String tenant, String code) {

    public LoginRequest {
        if (loginName == null || loginName.isBlank()) {
            throw new IllegalArgumentException("loginName is required");
        }
    }

    public TenantId tenantOrStandalone() {
        return tenant == null || tenant.isBlank() ? TenantId.STANDALONE : TenantId.parse(tenant);
    }
}

record OperatorView(
        String id,
        String tenant,
        List<String> roles,
        boolean passwordChangeRequired,
        boolean mfaEnrolled,
        boolean mfaEnrollmentRequired,
        boolean mfaVerifyRequired,
        String displayName) {

    static OperatorView of(
            Principal principal,
            boolean passwordChangeRequired,
            MfaStatus mfa,
            boolean mfaVerifyRequired,
            String displayName) {
        return new OperatorView(
                principal.id(),
                principal.tenant().toString(),
                principal.roles().stream().map(Enum::name).sorted().toList(),
                passwordChangeRequired,
                mfa.enrolled(),
                mfa.required() && !mfa.enrolled(),
                mfaVerifyRequired,
                displayName);
    }
}
