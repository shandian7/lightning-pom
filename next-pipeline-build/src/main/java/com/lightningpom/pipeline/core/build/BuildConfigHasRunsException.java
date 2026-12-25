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
package com.lightningpom.pipeline.core.build;

/**
 * A configuration still has runs, so deleting it would orphan the history those rows are. The store translates
 * the engine's refused reference into this; the route answers 409 with the sentence the operator can act on
 * (delete the runs first, or keep the configuration).
 */
public class BuildConfigHasRunsException extends RuntimeException {

    public BuildConfigHasRunsException(String message) {
        super(message);
    }
}
