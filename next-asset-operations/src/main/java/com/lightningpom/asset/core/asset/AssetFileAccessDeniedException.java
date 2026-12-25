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
 * The remote account was refused by the host's own filesystem permissions. This is not a platform role
 * refusal: the caller was allowed to ask, and the SSH account could not read the file. Keeping the two apart
 * matters because one is fixed by an operator's role and the other by the server's own permission bits.
 */
public class AssetFileAccessDeniedException extends RuntimeException {

    public AssetFileAccessDeniedException(String message) {
        super(message);
    }
}
