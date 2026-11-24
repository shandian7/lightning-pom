package com.lightningpom.core.port;

/**
 * The caller's end of one open container log stream.
 *
 * <p>Closing is how a caller that no longer reads stops the machine from following: the gateway sends
 * {@code DOCKER_LOG_CANCEL} for this stream and forgets its waiter, so a chunk that arrives afterwards has
 * nowhere to go. The close is idempotent and never throws - the socket may already be the reason nobody wants
 * the stream - which is why the method is declared without the checked exception {@link AutoCloseable} allows.
 *
 * <p>This is a handle rather than an interface because it is a value the use case hands back, not a
 * capability an adapter implements; the concrete stream belongs to the gateway that opened it.
 */
public abstract class DockerLogStream implements AutoCloseable {

    /** Stops following this stream and releases the gateway's waiter. */
    @Override
    public abstract void close();
}
