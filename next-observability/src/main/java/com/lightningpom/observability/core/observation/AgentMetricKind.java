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
package com.lightningpom.observability.core.observation;

/**
 * The metrics a 5-minute rollup stores one row per bucket for.
 *
 * <p>The names are the wire-facing words, not column names: the rollup table's CHECK and this enum move
 * together, and the history read route will translate CPU/LOAD/MEMORY/DISK into the console's labels.
 */
public enum AgentMetricKind {
    CPU,
    LOAD1,
    LOAD5,
    LOAD15,
    MEMORY,
    DISK,
    PROCESS_COUNT
}
