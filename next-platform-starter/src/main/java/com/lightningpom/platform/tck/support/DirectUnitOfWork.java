package com.lightningpom.platform.tck.support;

import com.lightningpom.core.port.UnitOfWork;
import java.util.function.Supplier;

/**
 * Runs the work in the caller's thread with no transaction around it.
 *
 * <p>Tests that exercise code holding a {@link UnitOfWork} - a WebSocket handler, a reconciler - need a
 * unit of work only because the object under test takes one, not because the test asserts atomicity. A
 * facade is the honest fake there, and it lives in this bundle so the delivery and adapter modules share
 * one spelling instead of keeping a private copy each. The TCK jar is the only place a test-scope helper
 * can be shared without inventing a module for it.
 */
public final class DirectUnitOfWork implements UnitOfWork {

    public static final DirectUnitOfWork INSTANCE = new DirectUnitOfWork();

    private DirectUnitOfWork() {}

    @Override
    public <T> T run(Supplier<T> work) {
        return work.get();
    }
}
