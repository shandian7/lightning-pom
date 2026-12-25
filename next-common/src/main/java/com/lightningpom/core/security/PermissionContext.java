/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.core.security;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;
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

    private static final ScopedValue<Context> CURRENT = ScopedValue.newInstance();

    private static final System.Logger LOG = System.getLogger(PermissionContext.class.getName());
    private static final LongAdder MISSING_OBSERVATIONS = new LongAdder();
    private static final LongAdder INVALID_OBSERVATIONS = new LongAdder();

    /**
     * The captured value for work submitted while no snapshot is bound. A non-null sentinel is required
     * because {@link ScopedValue#where} refuses null, and an empty snapshot would be the wrong answer: it
     * would turn the legacy fallback into a blanket deny on every async worker.
     */
    private static final PermissionSnapshot LEGACY =
            new PermissionSnapshot(Set.of(), Set.of(), Set.of(), Map.of(), false, List.of());

    /**
     * What one lookup found. The two failure states are separate on purpose: MISSING means nothing was
     * bound, INVALID means something was bound and could not be trusted (a token whose snapshot could not
     * be resolved). Collapsing them into one null is exactly the ambiguity that let a missing context
     * read as a whole-tenant scope.
     */
    public enum ContextState {
        BOUND,
        LEGACY_PERMITTED,
        MISSING,
        INVALID
    }

    public record Context(ContextState state, PermissionSnapshot snapshot, String detail) {

        static Context bound(PermissionSnapshot snapshot) {
            return new Context(ContextState.BOUND, java.util.Objects.requireNonNull(snapshot), "");
        }

        static Context legacy(String entryName) {
            return new Context(ContextState.LEGACY_PERMITTED, LEGACY, entryName);
        }

        static Context missing() {
            return new Context(
                    ContextState.MISSING,
                    null,
                    "no permission context is bound on this thread; refusing rather than assuming"
                            + " the legacy tenant-wide fallback");
        }

        static Context invalid(String detail) {
            return new Context(ContextState.INVALID, null, detail);
        }
    }

    /** Test-fixture only; see {@link #set(PermissionSnapshot)}. */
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
        return ScopedValue.where(CURRENT, Context.bound(snapshot)).call(work::get);
    }

    /**
     * The explicit opt-in for a background entry that has no caller to bind: the permit is named and an
     * archtest maps every name to a registered accepted risk in {@code docs/security/accepted-risks.md}.
     * Nothing falls back without saying which entry it is.
     */
    public static void legacyEntry(String entryName, Runnable work) {
        ScopedValue.where(CURRENT, Context.legacy(entryName)).run(work);
    }

    /**
     * The deferred form, for work handed to an executor: the same named permit, returned as the task
     * itself so {@code execute} receives a {@code Runnable}.
     */
    public static Runnable legacyTask(String entryName, Runnable work) {
        return () -> ScopedValue.where(CURRENT, Context.legacy(entryName)).run(work);
    }

    /** The value form of {@link #legacyEntry(String, Runnable)}. */
    public static <T> T legacyEntry(String entryName, Supplier<T> work) {
        return ScopedValue.where(CURRENT, Context.legacy(entryName)).call(work::get);
    }

    /** A supplier whose body may fail with anything; the interceptor shape needs it. */
    @FunctionalInterface
    public interface ThrowingSupplier<T> {
        T get() throws Throwable;
    }

    /** The throwable-tolerant form, for callers such as a JUnit interceptor that must pass failures through. */
    public static <T> T legacyEntryThrown(String entryName, ThrowingSupplier<T> work) throws Throwable {
        try {
            return ScopedValue.where(CURRENT, Context.legacy(entryName)).call(work::get);
        } catch (Exception checked) {
            throw checked;
        }
    }

    /**
     * Binds the distinct "bound but unusable" state: something was presented - a token, an envelope -
     * and resolving it failed. Callers that reach this deny the request rather than treating the
     * failure as an absent context.
     */
    public static void invalidEntry(String detail, Runnable work) {
        ScopedValue.where(CURRENT, Context.invalid(detail)).run(work);
    }

    /** The value form of {@link #invalidEntry(String, Runnable)}. */
    public static <T> T invalidEntry(String detail, Supplier<T> work) {
        return ScopedValue.where(CURRENT, Context.invalid(detail)).call(work::get);
    }

    /**
     * The checked-exception form, for callers such as a servlet filter whose work throws {@code IOException}
     * and {@code ServletException}. {@link ScopedValue#call} is declared to throw {@code Exception} whatever the
     * lambda throws, so this method rethrows each checked cause through the caller's own handler; the generic
     * bound keeps the caller's declared exceptions precise rather than forcing a catch of bare {@code Exception}.
     */
    public static <T, E extends Exception> T callChecked(PermissionSnapshot snapshot, CheckedSupplier<T, E> work)
            throws Exception {
        return ScopedValue.where(CURRENT, Context.bound(snapshot)).call(work::get);
    }

    /** The void form of {@link #callWith(PermissionSnapshot, Supplier)}. */
    public static void runWith(PermissionSnapshot snapshot, Runnable work) {
        ScopedValue.where(CURRENT, Context.bound(snapshot)).run(work);
    }

    /**
     * Captures the current authorization state for work that will run on another thread.
     *
     * <p>A {@link ScopedValue} does not cross a thread boundary and a thread-local would leak, so an async
     * worker has to carry the context explicitly. The returned runnable binds exactly what was captured
     * for its own dynamic extent - a real snapshot, or the same named permit - so the worker cannot
     * accidentally inherit a context belonging to the thread it lands on.
     */
    public static Runnable capture(Runnable work) {
        return capture(currentContext(), work);
    }

    /**
     * The thread-crossing half, for callers that already captured the context and want to add their own
     * wrapping (an executor carrying the MDC alongside, say).
     *
     * <p>What crosses is what was captured, and nothing else: a real snapshot travels as itself, a named legacy
     * permit keeps its name (so the registry still describes what ran), and anything else arrives as MISSING so
     * the worker fails closed instead of inheriting a whole-tenant scope from the thread it lands on.
     */
    public static Runnable capture(Context captured, Runnable work) {
        return () -> ScopedValue.where(CURRENT, captured.state() == ContextState.MISSING ? Context.missing() : captured)
                .run(work);
    }

    /**
     * The full state of this thread's context. Boundaries that must tell "nothing bound" from "bound
     * but unusable" read this rather than {@link #current()}.
     */
    public static Context currentContext() {
        // A test fixture is an explicit choice by the test and outranks the default legacy permit the
        // global extension binds, so a test can still stage a real snapshot.
        PermissionSnapshot fixture = TEST_FIXTURE.get();
        if (fixture != null) {
            return Context.bound(fixture);
        }
        Context bound = CURRENT.isBound() ? CURRENT.get() : null;
        if (bound != null) {
            if (bound.state() == ContextState.INVALID) {
                INVALID_OBSERVATIONS.increment();
                LOG.log(System.Logger.Level.ERROR, "a permission context was bound but unusable: " + bound.detail());
            }
            return bound;
        }
        MISSING_OBSERVATIONS.increment();
        LOG.log(System.Logger.Level.ERROR, "a permission decision found no bound context on this thread");
        return Context.missing();
    }

    /** Counters for the refusal states; read by the deployment's metrics and by gate tests. */
    public static long missingObservations() {
        return MISSING_OBSERVATIONS.sum();
    }

    public static long invalidObservations() {
        return INVALID_OBSERVATIONS.sum();
    }

    /** The sentinel a legacy permit carries; kept visible so the authorizer can recognise it. */
    public static PermissionSnapshot legacySentinel() {
        return LEGACY;
    }

    public static PermissionSnapshot current() {
        Context context = currentContext();
        return context.state() == ContextState.BOUND ? context.snapshot() : null;
    }

    /** A supplier that may throw a checked exception; the type parameter keeps each caller's exception precise. */
    @FunctionalInterface
    public interface CheckedSupplier<T, E extends Exception> {
        T get() throws E;
    }
}
