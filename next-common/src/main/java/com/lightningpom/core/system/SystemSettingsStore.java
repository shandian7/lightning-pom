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
package com.lightningpom.core.system;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * The installation's setting rows. No tenant column: a setting belongs to the installation, not to a tenant.
 *
 * <p>Which names exist and what makes a value legal is the application's decision, not this port's; the store
 * only reads and writes the rows it is handed.
 */
public interface SystemSettingsStore {

    /** Every stored row, ordered by name. Names with no row are absent, not empty. */
    Map<String, String> readAll();

    Optional<String> read(String key);

    /** Writes one name, inserting the row when it does not exist yet. */
    void write(String key, String value, String actor, Instant now);
}
