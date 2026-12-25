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

import com.lightningpom.core.build.BuildRun;
import com.lightningpom.protocol.BuildLogChunk;
import java.util.List;

/** One run and the transcript the platform still holds for it: what a poll answers with. */
public record BuildRunSnapshot(BuildRun run, List<BuildLogChunk> chunks) {

    public BuildRunSnapshot {
        if (chunks == null) {
            throw new IllegalArgumentException("a snapshot carries a chunk list, empty when there is none");
        }
        chunks = List.copyOf(chunks);
    }
}
