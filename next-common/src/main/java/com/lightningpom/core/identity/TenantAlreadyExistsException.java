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

import com.lightningpom.core.TenantId;

/**
 * Raised when a tenant id is already registered.
 *
 * <p>Carried rather than turned into a boolean because the caller of {@code create} is minting a fresh id and
 * cannot recover: reaching this line means a collision was attempted, which is worth naming in the answer.
 */
public class TenantAlreadyExistsException extends RuntimeException {

    public TenantAlreadyExistsException(TenantId tenant) {
        super("tenant " + tenant + " already exists");
    }
}
