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
package com.lightningpom.core.security;

import java.util.Set;

/**
 * Who must use a second factor.
 *
 * <p>This policy is consulted only when a deployment explicitly enables role-based enforcement. With the
 * default optional mode, enrollment belongs to the account and only a confirmed factor is challenged at sign-in.
 * When enforcement is enabled, the decision is about the roles a session stands with rather than the account.
 */
public final class MfaPolicy {

    private MfaPolicy() {}

    public static boolean requiredFor(Set<Role> roles) {
        return roles.contains(Role.OWNER) || roles.contains(Role.OPERATOR);
    }
}
