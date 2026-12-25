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
package com.lightningpom.pipeline.client;

import java.nio.file.Path;

/**
 * The control plane's own ground for files that are crossing it.
 *
 * <p>The spool belongs to the asset-operations service: a release reads its manifest out of the spool and
 * then hands the same ground back, so the copy does not outlive the request. This port is the pipeline
 * service's way of taking part in that.
 */
public interface TransferSpool {

    /** Where one transfer's file is published before it is read. */
    Path allocateDownload(String transferId);

    /** Takes back one file that has been read. */
    void discard(Path file);
}
