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
 * An extraction that began uploading and then failed. Remote files already written cannot be rolled back, so
 * the count of completed files travels with the failure instead of the platform pretending the operation was
 * atomic. The audit detail reports it; the caller still sees the ordinary refusal.
 */
public final class AssetFilePartialOperationException extends RuntimeException {

    private final int completed;

    public AssetFilePartialOperationException(int completed, Throwable cause) {
        super(completed + " file(s) were already written before the operation failed", cause);
        this.completed = completed;
    }

    /** Files that had been uploaded when the failure happened. */
    public int completed() {
        return completed;
    }
}
