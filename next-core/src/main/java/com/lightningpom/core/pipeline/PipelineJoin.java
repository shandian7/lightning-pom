package com.lightningpom.core.pipeline;

/** Join policy applied after a stage's dependency edges reach a terminal state. */
public record PipelineJoin(Mode mode, Integer quorum, boolean cancelRemaining) {

    public enum Mode {
        ALL,
        ANY,
        QUORUM
    }

    public PipelineJoin {
        mode = mode == null ? Mode.ALL : mode;
    }

    public static PipelineJoin all() {
        return new PipelineJoin(Mode.ALL, null, false);
    }
}
