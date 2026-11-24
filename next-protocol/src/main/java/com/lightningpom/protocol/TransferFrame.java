package com.lightningpom.protocol;

/**
 * Anything that belongs to one file transfer rather than one command.
 *
 * <p>The session needs this to route a decoded frame without knowing every frame type by name: the reply
 * queue is keyed by transfer, and asking each frame for its own id is less coupling than a switch over the
 * message table that has to be edited every time a frame is added.
 */
public interface TransferFrame {

    String transferId();
}
