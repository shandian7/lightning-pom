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
package com.lightningpom.core.identity;

/**
 * Whether a tenant appears on the pre-sign-in directory at all.
 *
 * <p>{@code PUBLIC} (the default for every existing row and every self-service founding) means the tenant is
 * listed by {@code GET /api/v1/login/tenants}. {@code HIDDEN} keeps it off that public list - the id is not
 * advertised to whoever walks up to the sign-in card - while sign-in itself still works for anyone who knows
 * the id, including through the {@code ?tenant=} link a deployment may hand out. It is a listing switch, not
 * an authentication control: membership is still what admits a caller, and only ever checked on the login
 * call.
 */
public enum TenantVisibility {
    PUBLIC,
    HIDDEN
}
