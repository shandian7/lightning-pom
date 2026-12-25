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
package com.lightningpom.pipeline.core.pipeline;

/**
 * How a persisted stage log chunk is stored.
 *
 * <p>The platform writes the identity encoding today; gzip is declared because the column and its CHECK
 * are the vocabulary, and a second encoding has to be a name both dialects agree on rather than a
 * literal that only one side writes.
 */
public enum PipelineLogEncoding {
    IDENTITY,
    GZIP
}
