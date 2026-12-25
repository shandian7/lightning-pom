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
 * The write was refused because the remote state is not what the caller based it on: a text body changed under
 * an editor's digest, an upload would overwrite without being asked to, a new name or directory already exists.
 *
 * <p>It is deliberately not a subclass of the not-found or permission refusals: 409 tells the operator to read
 * again or choose another name, which is a different next step from "the file is gone" or "the account may not
 * write here".
 */
public class AssetFileConflictException extends RuntimeException {

    public AssetFileConflictException(String message) {
        super(message);
    }
}
