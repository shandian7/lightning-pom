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
package com.lightningpom.asset.controlplane.transfer;

/**
 * An upload larger than this deployment allows, said out loud rather than cut off.
 *
 * <p>A separate type exists for one reason: the servlet container has its own limit
 * ({@code spring.servlet.multipart.max-file-size}, wired to the same number in {@code application.yml}) and
 * reports it as {@code MaxUploadSizeExceededException}. Both answers mean the same thing to the person
 * uploading, so both have to arrive as the same HTTP status — which is only possible if the platform's own
 * ceiling is expressible on its own.
 */
public class UploadTooLargeException extends RuntimeException {

    public UploadTooLargeException(String reason) {
        super(reason);
    }
}
