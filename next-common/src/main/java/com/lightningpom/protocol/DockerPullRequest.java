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
 * Asks one machine to pull one image. {@code auth} is absent for a public image; the control plane only
 * fills it from a registry row the caller's tenant owns.
 *
 * <p>{@code registryHost} is the canonical registry the image names, or null when the control plane sent no
 * credential. It exists so the agent can tell the engine which registry the credential belongs to: a header
 * without an address is offered to whatever host the reference happens to name, which is the exfiltration the
 * control plane refuses on its side. The field is append-only - an older agent that does not know it keeps
 * working, because unknown body fields are ignored.
 */
public record DockerPullRequest(String requestId, String image, DockerPullAuth auth, String registryHost) {

    /** The shape every caller used before the registry address was carried; no credential, no address. */
    public DockerPullRequest(String requestId, String image, DockerPullAuth auth) {
        this(requestId, image, auth, null);
    }

    public DockerPullRequest {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        DockerImageRef.require(image);
        if (registryHost != null && registryHost.isBlank()) {
            registryHost = null;
        }
        // An auth without an address is tolerated on purpose: it is the shape an older control plane sends, and
        // a new agent must keep serving a peer it predates. The pairing rule that matters is enforced where the
        // credential is decrypted, before this frame is built.
    }
}
