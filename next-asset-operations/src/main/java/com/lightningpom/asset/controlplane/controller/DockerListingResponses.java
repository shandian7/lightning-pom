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

import com.lightningpom.core.port.DockerListing;
import java.util.List;
import org.springframework.http.ResponseEntity;

/**
 * Wraps the Docker/Swarm list bodies in the array shape every client already reads and reports truncation
 * in the shared {@code X-LightningPom-Truncated} header, rather than a body wrapper that would break clients.
 */
final class DockerListingResponses {

    private DockerListingResponses() {}

    static <T> ResponseEntity<List<T>> ok(DockerListing<?> listing, List<T> body) {
        return ResponseEntity.ok()
                .header(DockerController.TRUNCATED_HEADER, Boolean.toString(listing.truncated()))
                .body(body);
    }
}
