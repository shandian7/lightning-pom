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
