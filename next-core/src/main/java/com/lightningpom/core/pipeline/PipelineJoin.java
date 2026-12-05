package com.lightningpom.core.pipeline;

/**
 * Join policy applied after a stage's dependency edges reach a terminal state.
 *
 * <p>An undeclared join is represented by an internal quorum sentinel: it still behaves and serializes as
 * plain ALL, but the compiler can require an explicit choice where independent branches reconverge. The
 * sentinel is never exposed through {@link #quorum()} or JSON, so existing contracts stay unchanged.
 */
public record PipelineJoin(Mode mode, Integer quorum, boolean cancelRemaining) {

    private static final int UNDECLARED_SENTINEL = Integer.MIN_VALUE;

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

    public static PipelineJoin implicit() {
        return new PipelineJoin(Mode.ALL, UNDECLARED_SENTINEL, false);
    }

    public boolean declared() {
        return quorum == null || quorum != UNDECLARED_SENTINEL;
    }

    @Override
    public Integer quorum() {
        return declared() ? quorum : null;
    }
}
