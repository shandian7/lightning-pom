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
package com.lightningpom.protocol;

import java.util.Objects;

/**
 * The engine accepted a service create or rewrite.
 *
 * <p>It carries the id the engine assigned on create and whether this was a create, so a caller that made a
 * new service can read it back. The new state is not here: a create returns only an id and an update returns
 * nothing at all in the engine's own API, so the platform cannot know the new version from the answer - a
 * caller that needs it reads the service list, the same way a shell says nothing about a process's later state.
 */
public record SwarmServiceUpsertResult(String requestId, String serviceId, boolean created) {

    public SwarmServiceUpsertResult {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(serviceId, "serviceId");
    }
}
