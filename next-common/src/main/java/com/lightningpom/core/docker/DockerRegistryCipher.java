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
package com.lightningpom.core.docker;

import com.lightningpom.core.asset.SealedSecret;

/**
 * Seals and opens registry credentials. The port hides the key and the envelope format from the use
 * cases; a row never holds anything this implementation did not produce.
 */
public interface DockerRegistryCipher {

    SealedSecret seal(DockerRegistryCredentials credentials);

    /** @throws IllegalStateException when this deployment's key cannot open the stored envelope */
    DockerRegistryCredentials open(SealedSecret sealed);
}
