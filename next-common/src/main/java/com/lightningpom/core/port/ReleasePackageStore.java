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

import java.nio.file.Path;

/**
 * The two byte-moving steps of an install: fetch the package, unpack it into place (upgrade centre P2).
 *
 * <p>A port because the executor lives in the application layer and HTTP plus tar are adapter concerns; the
 * bounds (a 1 GiB ceiling, no entry escaping its directory) are enforced by the implementation, so every
 * caller gets the same guarantees.
 */
public interface ReleasePackageStore {

    void download(String url, Path target);

    /**
     * Downloads when the channel serves the file, answering {@code false} when it does not (404/410). Used for
     * the optional {@code <package>.sha256}: a channel that never published one is not an error, because the
     * Ed25519 signature is the mandatory check.
     */
    boolean downloadIfPresent(String url, Path target);

    void unpack(Path archive, Path target);
}
