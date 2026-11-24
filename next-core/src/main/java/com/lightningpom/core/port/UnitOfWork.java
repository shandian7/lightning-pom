package com.lightningpom.core.port;

import java.util.function.Supplier;

/**
 * Runs a unit of work atomically. Kept as a port so the use cases stay free of a transaction
 * framework, and so a use case's atomicity is part of its contract rather than an annotation the
 * caller has to remember to add.
 *
 * <p>LightningPom shipped zero transaction boundaries across the whole server; multi-row writes were
 * individually committed, which is how a partially applied enrollment could survive.
 */
public interface UnitOfWork {

    <T> T run(Supplier<T> work);

    default void run(Runnable work) {
        run(() -> {
            work.run();
            return null;
        });
    }
}
