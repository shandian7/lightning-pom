package com.lightningpom.core.support;

import com.lightningpom.core.port.UnitOfWork;
import java.util.function.Supplier;

/**
 * Runs the work in the caller's thread with no transaction around it: the facade a use case test needs when
 * the class under test holds a {@link UnitOfWork} but the test asserts nothing about atomicity.
 *
 * <p>It sits in core's own test tree rather than in {@code next-core-tck}, and that is not an accident of
 * history: the TCK bundle compiles against {@code next-core}, so a test-scope dependency in this direction
 * would be a reactor cycle. The TCK bundle therefore keeps its own spelling of the same facade for the
 * adapters and deliveries, deliberately under a different simple name: two source files called
 * {@code DirectUnitOfWork} would be an ambiguous-class pair that every document citation has to
 * path-qualify (the inventory in {@code next-archtests} counts those pairs), and nothing is gained by
 * making the two modules' support classes share a name when they cannot share a class.
 */
public final class NoTransactionUnitOfWork implements UnitOfWork {

    public static final NoTransactionUnitOfWork INSTANCE = new NoTransactionUnitOfWork();

    private NoTransactionUnitOfWork() {}

    @Override
    public <T> T run(Supplier<T> work) {
        return work.get();
    }
}
