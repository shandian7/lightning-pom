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
package com.lightningpom.asset.core.service;

import com.lightningpom.core.asset.SealedSecret;
import java.util.Map;

/**
 * Seals and opens one service's environment variables. The envelope format is the implementation's business;
 * an empty map is not sealed at all (the caller stores null), so a service with no variables carries no envelope.
 */
public interface ServiceEnvironmentCipher {

    SealedSecret seal(Map<String, String> environment);

    /** @throws IllegalStateException when this deployment's key cannot open the stored envelope */
    Map<String, String> open(SealedSecret sealed);
}
