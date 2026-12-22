package com.lightningpom.core.port;

/**
 * The caller's end of one open exec session.
 *
 * <p>{@link #close()} is how a caller that no longer reads stops the machine from working for nobody: the
 * gateway sends {@code DOCKER_EXEC_CANCEL} for this process and forgets its waiter, so an output or exit that
 * arrives afterwards has nowhere to go. The close is idempotent and never throws - the socket may already be
 * the reason nobody wants the session - which is why the method is declared without the checked exception
 * {@link AutoCloseable} allows.
 *
 * <p>{@link #input} and {@link #closeInput} after the session ended are dropped rather than refused: a terminal
 * that closes as the operator types is ordinary, and the process's outcome is already on its way through the
 * listener.
 *
 * <p>This is a handle rather than an interface because it is a value the use case hands back, not a capability
 * an adapter implements; the concrete session belongs to the gateway that opened it.
 */
public abstract class DockerExec implements AutoCloseable {

    /** Writes one already-validated text to the process's stdin as UTF-8. */
    public abstract void input(String text);

    /** Closes stdin, which is an end of input rather than an end of the process. Idempotent. */
    public abstract void closeInput();

    /** Stops the session; the same operation as {@link #close()}, spelled for a terminal that ends it. */
    public void cancel() {
        close();
    }

    /** Stops the session and releases the gateway's waiter; idempotent and never throws. */
    @Override
    public abstract void close();
}
