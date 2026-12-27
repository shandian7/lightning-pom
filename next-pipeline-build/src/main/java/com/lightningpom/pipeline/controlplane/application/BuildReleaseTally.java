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
package com.lightningpom.pipeline.controlplane.application;

import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import java.util.List;

/** The per-batch terminal tally of {@link BuildReleaseRunner}: succeeded/failed targets and delivered artifacts. */
final class BuildReleaseTally {

    private BuildReleaseTally() {}

    static Value of(BuildReleaseStore releases, BuildReleaseBatch batch) {
        int succeeded = 0;
        int failed = 0;
        int artifactCount = 0;
        long artifactBytes = 0;
        List<com.lightningpom.pipeline.core.build.BuildRelease> current = releases.targets(batch.tenant(), batch.id());
        for (com.lightningpom.pipeline.core.build.BuildRelease target : current) {
            if (target.status() == BuildReleaseStatus.SUCCEEDED) {
                succeeded++;
            } else if (target.status() == BuildReleaseStatus.FAILED) {
                failed++;
            }
            artifactCount += target.artifactCount();
            artifactBytes += target.artifactBytes();
        }
        return new Value(succeeded, failed, artifactCount, artifactBytes, current.size());
    }

    record Value(int succeeded, int failed, int artifactCount, long artifactBytes, int total) {}
}
