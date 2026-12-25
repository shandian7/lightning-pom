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
 * The file manager's staging area or its archive slots are already committed to somebody else's request.
 *
 * <p>Extraction and compression both hold a copy of the bytes on the control plane before anything reaches the
 * host. One account with {@code MANAGE_FILES} could otherwise open enough of them to fill the temporary disk or
 * the request pool, which is a denial of service against every tenant on the instance. The refusal is temporary
 * by construction - the operator retries when the other request finishes - so it is a 503, not a 400.
 */
public class AssetFileCapacityException extends RuntimeException {

    public AssetFileCapacityException(String message) {
        super(message);
    }
}
