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
package com.lightningpom.core.system;

import java.util.Optional;

/**
 * Where releases come from (P1 of the upgrade centre).
 *
 * <p>The platform never accepts a repository address or a tag from a caller - the address is deployment
 * configuration and the tag is chosen by this port - so the trust boundary the platform already holds
 * ("no arbitrary URL") is not moved, only implemented. Two implementations exist: Gitee tags/releases for
 * the public repository, and the local {@code upgrades/} directory for an air-gapped install.
 */
public interface ReleaseChannel {

    /** The newest release of a component ({@code platform} or {@code agent}), or empty when none is known. */
    Optional<ReleaseInfo> latest(String component);

    /** One exact version, or empty when the channel does not carry it. */
    Optional<ReleaseInfo> byVersion(String component, String version);
}
