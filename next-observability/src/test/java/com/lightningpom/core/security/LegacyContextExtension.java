package com.lightningpom.core.security;

import java.lang.reflect.Method;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.InvocationInterceptor;
import org.junit.jupiter.api.extension.ReflectiveInvocationContext;

/**
 * Binds the legacy permission permit for every test method, unless the test opted out.
 *
 * <p>The default is a binding, not an absence: production refuses when nothing is bound, so a test that
 * inherited the old implicit fallback would otherwise fail loudly - and silently relying on a fallback is
 * exactly what the contract change removes. Binding the same named permit the production background entries
 * use keeps the enum-role semantics available while making the dependency visible in one place, registered
 * through {@code META-INF/services} with autodetection enabled in {@code junit-platform.properties}.
 */
public final class LegacyContextExtension implements InvocationInterceptor {

    @Override
    public void interceptTestMethod(
            Invocation<Void> invocation,
            ReflectiveInvocationContext<Method> invocationContext,
            ExtensionContext extensionContext)
            throws Throwable {
        if (strict(extensionContext)) {
            invocation.proceed();
            return;
        }
        String entry = extensionContext.getRequiredTestClass().getName()
                + "#"
                + extensionContext.getRequiredTestMethod().getName();
        try {
            PermissionContext.legacyEntryThrown(entry, () -> {
                invocation.proceed();
                return null;
            });
        } catch (Throwable refused) {
            throw refused;
        }
    }

    private static boolean strict(ExtensionContext context) {
        return context.getRequiredTestMethod().isAnnotationPresent(StrictPermissionContext.class)
                || context.getRequiredTestClass().isAnnotationPresent(StrictPermissionContext.class);
    }
}
