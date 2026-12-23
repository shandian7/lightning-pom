package com.lightningpom.protocol;

/**
 * The container transitions an operator may ask for.
 *
 * <p>{@link #UNPAUSE} is here because {@link #PAUSE} without it is a one-way door: a paused container
 * answers no traffic and cannot be resumed through the platform, so the pair has to ship together.
 * {@link #REMOVE} is the only action that takes a force flag.
 */
public enum DockerContainerAction {
    START,
    STOP,
    RESTART,
    PAUSE,
    UNPAUSE,
    REMOVE
}
