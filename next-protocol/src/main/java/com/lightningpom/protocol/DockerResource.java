package com.lightningpom.protocol;

/**
 * The four lists a Docker read face offers.
 *
 * <p>One request frame carries this instead of four request frames: the resource is data, not a different
 * conversation, and the answer still has its own typed frame so neither end has to guess what a payload
 * holds. Codes are append-only; adding a resource is a new constant, not a new number.
 */
public enum DockerResource {
    CONTAINERS,
    IMAGES,
    NETWORKS,
    VOLUMES
}
