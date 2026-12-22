package com.lightningpom.pipeline.core.build;

import com.lightningpom.core.build.BuildReleaseBatch;
import java.util.List;

/**
 * One release read: the request-level row and every target row it wrote.
 *
 * <p>The view is one object because the console never wants one without the other: the batch answers "how many
 * succeeded", the targets answer "which machine failed and why". Both are read from the same tenant and the
 * same batch id, so a caller cannot assemble a batch from one tenant and targets from another.
 */
public record BuildReleaseSnapshot(BuildReleaseBatch batch, List<BuildRelease> targets) {

    public BuildReleaseSnapshot {
        if (batch == null) {
            throw new IllegalArgumentException("a release snapshot needs its batch");
        }
        targets = targets == null ? List.of() : List.copyOf(targets);
        if (targets.size() != batch.targetCount()) {
            throw new IllegalArgumentException("release " + batch.id() + " says " + batch.targetCount()
                    + " targets but has " + targets.size() + " rows");
        }
    }
}
