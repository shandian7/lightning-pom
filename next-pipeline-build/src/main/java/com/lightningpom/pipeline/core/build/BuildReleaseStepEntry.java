package com.lightningpom.pipeline.core.build;

/**
 * One step row with the target it belongs to, for a reader that wants the machine rather than its id.
 *
 * <p>{@code target} is null exactly for the shared pull steps. Attaching the target row here rather than
 * denormalising the machine into every step keeps one copy of "which root/path this target names".
 */
public record BuildReleaseStepEntry(BuildReleaseStep step, BuildRelease target) {

    public BuildReleaseStepEntry {
        if (step == null) {
            throw new IllegalArgumentException("a step entry needs its step");
        }
        if ((step.targetId() == null) != (target == null)) {
            throw new IllegalArgumentException("step " + step.sequence() + " and its target do not agree");
        }
    }
}
