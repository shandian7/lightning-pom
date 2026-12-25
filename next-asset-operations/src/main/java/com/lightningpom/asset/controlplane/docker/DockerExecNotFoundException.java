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
 * An exec session this instance is not holding for this tenant, machine and container. Answered as 404 so a
 * caller cannot tell "never existed" from "belongs to somebody else".
 */
public final class DockerExecNotFoundException extends RuntimeException {

    public DockerExecNotFoundException(String message) {
        super(message);
    }
}
