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
package com.lightningpom.asset.controlplane.docker;

/**
 * The exec registry has no room for another running session: the platform's own ceiling is reached, not a
 * fault in the request. The handler answers it as 429 with {@code Retry-After}, because "wait for one to
 * finish" is advice a client can act on - the same shape the terminal's capacity exception keeps.
 */
public final class DockerExecCapacityException extends RuntimeException {

    public DockerExecCapacityException(String message) {
        super(message);
    }
}
