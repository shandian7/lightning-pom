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
 * The remote host answered that the named path does not exist. It is a fact from the host, not a platform
 * refusal, so the HTTP surface answers 404 with the same code it uses for a missing row.
 */
public class AssetFileNotFoundException extends RuntimeException {

    public AssetFileNotFoundException(String message) {
        super(message);
    }
}
