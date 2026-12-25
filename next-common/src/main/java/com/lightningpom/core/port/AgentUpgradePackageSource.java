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
package com.lightningpom.core.port;

import com.lightningpom.core.system.PackageCompatibility;
import com.lightningpom.protocol.AgentUpgradeOffer;
import java.util.Optional;

/** The configured signed package: bytes, detached signature, and the trust anchor used to verify both. */
public interface AgentUpgradePackageSource {

    /** The version this package carries - the channel's newest agent release, never a caller's string. */
    String version();

    byte[] bytes() throws Exception;

    byte[] signature() throws Exception;

    String packageName();

    String sha256Hex(byte[] bytes);

    String minVersion();

    boolean verify(byte[] bytes, byte[] signature) throws Exception;

    int compareVersions(String left, String right);

    /**
     * What the package itself says about the peers and machines it can live with, read out of the signed
     * bytes rather than out of anyone's metadata. Empty when the package carries no declaration.
     */
    default Optional<PackageCompatibility> compatibility() {
        return Optional.empty();
    }

    AgentUpgradeOffer offer(String upgradeId, String transferId, String toVersion, byte[] bytes, byte[] signature);
}
