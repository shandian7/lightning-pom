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
package com.lightningpom.audit.core.geo;

import java.util.Optional;

/** Persistence of the single platform-wide geo dataset row; the domain owns the lookup, not the SQL. */
public interface IpGeoStore {

    /** Metadata of the stored dataset, or empty when none has been imported. */
    Optional<Meta> meta();

    /** The dataset text for {@code revision}, or empty when the row changed or vanished in between. */
    Optional<String> contentFor(String revision);

    /** Replaces the single dataset row. */
    void save(Meta meta, String content);

    /** The stored dataset's facts; {@code revision} identifies the exact content version. */
    record Meta(
            String revision,
            String source,
            String fileName,
            int rowCount,
            long sizeBytes,
            String updatedBy,
            long updatedAtEpochMillis) {}
}
