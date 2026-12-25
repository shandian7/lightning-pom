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

/**
 * The chain's verbs that more than one core package has to name the same way.
 *
 * <p>An action constant normally belongs to the class that appends its row, and that is still where the
 * vocabulary is read from: {@code BindOidcIdentityUseCase} keeps declaring both verbs below for its own
 * callers. The sign-in resolver writes the binding row too, though, and it lives in
 * {@code com.lightningpom.core.identity}. Importing that use case only to borrow a string made identity
 * depend on usecase - the cycle {@code no_cycles_between_core_subpackages} now refuses - so the value
 * lives here, in the audit vocabulary both sides already import, and the writer re-exports it under the
 * name its callers have always used.
 */
public final class AuditActions {

    /** A verified external subject was bound to an existing local account by the automatic sign-in path. */
    public static final String OIDC_BIND = "identity.oidc.bind";

    /** An OWNER removed an external identity from an account. */
    public static final String OIDC_UNBIND = "identity.oidc.unbind";

    private AuditActions() {}
}
