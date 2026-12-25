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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.script.ScriptKind;
import java.time.Instant;
import java.util.UUID;

/**
 * One stored script, as the asset-operations service reports it.
 *
 * <p>The record is the script library's row seen from outside the owning service: the same fields, in the
 * same order, and no more. The body is carried because the library is read by the monitoring role and a
 * script carries no secret by construction - injection happens at run time, from the credential envelope.
 */
public record ScriptRecord(
        UUID id,
        TenantId tenant,
        String name,
        String description,
        String body,
        String defaultArgs,
        Instant createdAt,
        String createdBy,
        Instant updatedAt,
        String updatedBy,
        ScriptKind kind) {}
