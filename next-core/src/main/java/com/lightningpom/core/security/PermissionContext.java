package com.lightningpom.core.security;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The effective permissions of the request currently being served.
 *
 * <p>The filter binds a snapshot after authentication; use cases read it through RoleBasedAuthorizer. Tests and
 * system entries that run without a request keep the legacy static grant table, which is exactly the
 * migration path from the enum roles to the role rows.
 *
 * <p>JDK 25 binds this with a {@link ScopedValue} instead of a thread-local. The difference is not cosmetic: a
 * scoped value is immutable for the dynamic extent of a call, so the old save/restore dance - capture the
 * previous value, set, then put it back in a finally block - cannot leak a stale snapshot onto a pooled
 * virtual thread, because there is no setter. A binding exists only inside the {@code callWith}/{@code runWith}
 * lambda and is gone the moment it returns, including on an exception.
 *
 * <p>{@link #current()} deliberately returns {@code null} when nothing is bound rather than calling
 * {@link ScopedValue#get()}, which would throw. The callers use null as "no request snapshot, fall back to the
 * legacy role table", and changing that would change behaviour for every scheduler and test entry point.
 * {@code ScopedValue.orElse} rejects a null default, so the unbound case is recognised through a sentinel.
 */
public final class PermissionContext {

    private static final ScopedValue<PermissionSnapshot> CURRENT = ScopedValue.newInstance();

    /** ScopedValue.orElse rejects null, so an unbound lookup needs a non-null sentinel it can recognise. */
    private static final PermissionSnapshot UNBOUND =
            new PermissionSnapshot(Set.of(), Set.of(), Set.of(), Map.of(), false, List.of());

    /**
     * The captured value for work submitted while no snapshot is bound. A non-null sentinel is required
     * because {@link ScopedValue#where} refuses null, and an empty snapshot would be the wrong answer: it
     * would turn the legacy fallback into a blanket deny on every async worker.
     */
    private static final PermissionSnapshot LEGACY =
            new PermissionSnapshot(Set.of(), Set.of(), Set.of(), Map.of(), false, List.of());

    /**
     * A test-only fallback for fixtures that set a snapshot in {@code @BeforeEach} and clear it in
     * {@code @AfterEach}: JUnit callbacks cannot wrap a test body in a scoped binding, because a scope must
     * stay on the call stack that opened it. No production code writes this - the four binding sites use
     * {@link #callWith}/{@link #runWith}/{@link #callChecked} (or {@link #capture} for another thread), and a grep gate
     * keeps it that way.
     */
    private static final ThreadLocal<PermissionSnapshot> TEST_FIXTURE = new ThreadLocal<>();

    private PermissionContext() {}

    /** Test-fixture only; production code must use {@link #callWith}, {@link #runWith} or {@link #callChecked}. */
    public static void set(PermissionSnapshot snapshot) {
        TEST_FIXTURE.set(snapshot);
    }

    /** Test-fixture only; see {@link #set(PermissionSnapshot)}. */
    public static void clear() {
        TEST_FIXTURE.remove();
    }

    /** Runs {@code work} with {@code snapshot} bound for exactly its dynamic extent. */
    public static <T> T callWith(PermissionSnapshot snapshot, Supplier<T> work) {
        return ScopedValue.where(CURRENT, snapshot).call(work::get);
    }

    /**
     * The checked-exception form, for callers such as a servlet filter whose work throws {@code IOException}
     * and {@code ServletException}. {@link ScopedValue#call} is declared to throw {@code Exception} whatever the
     * lambda throws, so this method rethrows each checked cause through the caller's own handler; the generic
     * bound keeps the caller's declared exceptions precise rather than forcing a catch of bare {@code Exception}.
     */
    public static <T, E extends Exception> T callChecked(PermissionSnapshot snapshot, CheckedSupplier<T, E> work)
            throws Exception {
        return ScopedValue.where(CURRENT, snapshot).call(work::get);
    }

    /** The void form of {@link #callWith(PermissionSnapshot, Supplier)}. */
    public static void runWith(PermissionSnapshot snapshot, Runnable work) {
        ScopedValue.where(CURRENT, snapshot).run(work);
    }

    /**
     * Captures the current authorization state for work that will run on another thread.
     *
     * <p>A {@link ScopedValue} does not cross a thread boundary and a thread-local would leak, so an async
     * worker has to carry the snapshot explicitly. The returned runnable binds the captured value for its
     * own dynamic extent; when there was no snapshot at capture time it binds the legacy sentinel so the
     * worker cannot accidentally inherit a snapshot belonging to the thread it lands on.
     */
    public static Runnable capture(Runnable work) {
        PermissionSnapshot snapshot = current();
        return () -> {
            if (snapshot == null) {
                ScopedValue.where(CURRENT, LEGACY).run(work);
            } else {
                runWith(snapshot, work);
            }
        };
    }

    public static PermissionSnapshot current() {
        PermissionSnapshot bound = CURRENT.orElse(UNBOUND);
        if (bound == UNBOUND) {
            return TEST_FIXTURE.get();
        }
        return bound == LEGACY ? null : bound;
    }

    /** A supplier that may throw a checked exception; the type parameter keeps each caller's exception precise. */
    @FunctionalInterface
    public interface CheckedSupplier<T, E extends Exception> {
        T get() throws E;
    }
}
