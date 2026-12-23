package com.lightningpom.core.security;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Opts a test out of the default permission context.
 *
 * <p>Every test runs under an explicitly named legacy permit by default (see
 * {@link LegacyContextExtension}), so the old behaviour is unchanged without editing each test. A test that
 * wants the production contract - no context bound, authorization refused - carries this annotation on the
 * class or the method. Opting out is a decision, so every annotated class is listed in
 * {@code next-archtests/permission-strict-optouts.tsv}; adding one means updating that ledger in the same
 * change.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface StrictPermissionContext {}
