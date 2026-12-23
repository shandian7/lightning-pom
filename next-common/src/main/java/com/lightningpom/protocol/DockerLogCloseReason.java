package com.lightningpom.protocol;

/** Why a container log stream sent its last frame: the engine finished, or the control plane cancelled it. */
public enum DockerLogCloseReason {
    /** The snapshot was delivered, or a followed container stopped writing and the engine completed. */
    COMPLETED,
    /** The control plane asked to stop, or the agent's session ended under the stream. */
    CANCELLED
}
