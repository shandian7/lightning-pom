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
package com.lightningpom.core.variable;

import com.lightningpom.core.TenantId;
import java.util.Map;

/**
 * The tenant variables a run merges into its own values.
 *
 * <p>It is an interface rather than the stored implementation because two callers need two lifetimes: a run
 * asks once and receives plaintext, while tests and deployments without the feature answer an empty map without
 * reaching a store. {@link #NONE} is a real answer, not a null check at every call site.
 *
 * <p>Precedence is the caller's job, not this interface's: a run parameter with the same name must win, and the
 * only place that knows both maps is the run use case.
 */
public interface TenantVariableResolver {

    /** Every value the tenant declared, secrets already opened. Names follow the script placeholder rule. */
    Map<String, String> values(TenantId tenant);

    /** The deployment that has no tenant variables: every run executes exactly as it did before variables existed. */
    TenantVariableResolver NONE = tenant -> Map.of();
}
