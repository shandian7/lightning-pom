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

/**
 * The host presented a key different from the one pinned for this asset. This is refused before any
 * credential is offered; the answer names both fingerprints so an operator can compare them out of
 * band, and the only way past it is an explicit fingerprint reset.
 */
public class HostKeyChangedException extends RuntimeException {

    private final String pinned;
    private final String presented;

    public HostKeyChangedException(String pinned, String presented) {
        super("host key changed: pinned " + pinned + ", presented " + presented);
        this.pinned = pinned;
        this.presented = presented;
    }

    public String pinned() {
        return pinned;
    }

    public String presented() {
        return presented;
    }
}
