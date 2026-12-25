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
package com.lightningpom.asset.core.asset;

import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;

/**
 * Opens a connection to an asset and authenticates, without starting a shell.
 *
 * <p>Kept as a port so the use cases and the API can be tested without a host; the production adapter
 * is also where the host key is checked, because the check has to happen before a password or a key
 * is offered to the other side.
 */
public interface SshProbe {

    /**
     * @param asset       the target and the fingerprint to require; {@code null} fingerprint means first contact
     * @param credentials the opened secret
     * @return the fingerprint the host presented
     * @throws AssetUnreachableException when no connection can be established
     * @throws SshAuthFailedException    when the host refuses the credentials
     * @throws HostKeyChangedException   when a pinned fingerprint no longer matches
     * @throws InvalidKeyMaterialException when the stored key cannot be read
     */
    ProbeResult probe(Asset asset, AssetCredentials credentials);
}
