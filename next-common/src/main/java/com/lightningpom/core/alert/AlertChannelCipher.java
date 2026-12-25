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
package com.lightningpom.core.alert;

import com.lightningpom.core.asset.SealedSecret;

/** Seals and opens one channel config. The envelope format is the implementation's business. */
public interface AlertChannelCipher {

    SealedSecret seal(AlertChannelConfig config);

    /** @throws IllegalStateException when this deployment's key cannot open the stored envelope */
    AlertChannelConfig open(SealedSecret sealed);
}
