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
package com.lightningpom.identity.client;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.variable.TenantVariable;
import java.time.Instant;

/**
 * The tenant's environment variables, as the system-config service owns them.
 *
 * <p>The console's routes stay in identity; every read and write crosses through this port so the owning
 * service authorizes, seals and audits the row exactly once.
 */
public interface TenantVariableClient {

    /** One page of variable metadata, names only; a value never travels back to the console. */
    PageResult<TenantVariable> page(Principal caller, PageRequest request);

    /** Declares or replaces one variable. */
    TenantVariable set(Principal caller, String key, String value, boolean secret, Instant now);

    /** Removes one variable; the answer says whether there was one to remove. */
    boolean delete(Principal caller, String key, Instant now);
}
