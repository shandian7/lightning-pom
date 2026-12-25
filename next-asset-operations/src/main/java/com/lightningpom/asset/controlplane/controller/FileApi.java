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
package com.lightningpom.asset.controlplane.controller;

import com.lightningpom.asset.controlplane.application.FileStreamService.Download;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

record PushView(String transferId, long sizeBytes, String sha256) {}

record TextView(String text, long sizeBytes, boolean truncated, boolean binary) {}

record WriteView(String backupPath) {}

record TextWriteBody(String rootId, String path, String content) {}

record PathBody(String rootId, String path) {}

record RenameBody(String rootId, String path, String targetPath) {}

record ChmodBody(String rootId, String path, String mode) {}

/** Request bounds and list-response shaping shared by the file routes. */
final class FileApiSupport {

    private FileApiSupport() {}

    static int bounded(String field, int value, int max) {
        if (value < 1 || value > max) {
            throw new IllegalArgumentException(field + " must be between 1 and " + max);
        }
        return value;
    }

    static long nonNegative(String field, long value) {
        if (value < 0) {
            throw new IllegalArgumentException(field + " cannot be negative");
        }
        return value;
    }

    static <T> ResponseEntity<List<T>> listing(boolean truncated, List<T> entries) {
        return ResponseEntity.ok()
                .header(FileController.TRUNCATED_HEADER, Boolean.toString(truncated))
                .body(entries);
    }

    static void describeDownload(Download download, String fileName, HttpServletResponse response) {
        response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
        response.setContentLengthLong(download.sizeBytes());
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"");
        response.setHeader("X-File-Sha256", download.sha256().toHex());
    }
}
