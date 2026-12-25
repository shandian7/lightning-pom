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
package com.lightningpom.asset.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.controlplane.application.DockerPullApplicationService;
import com.lightningpom.asset.controlplane.application.FileStreamService;
import com.lightningpom.asset.controlplane.docker.DockerPullRegistry;
import com.lightningpom.asset.controlplane.docker.DockerPullService;
import com.lightningpom.asset.controlplane.transfer.TransferSpool;
import com.lightningpom.identity.controlplane.application.OidcSignInService;
import com.lightningpom.identity.controlplane.controller.OidcController;
import com.lightningpom.identity.controlplane.oidc.OidcProviderClient;
import com.lightningpom.identity.controlplane.oidc.OidcTokenVerifier;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The A-6 boundary, pinned at the place the compiler cannot see it: what a controller's own collaborators are.
 *
 * <p>A controller that takes {@code TransferSpool}, {@code DockerPullService} or {@code OidcProviderClient} in its
 * constructor compiles and works, which is why the staging and protocol rules had grown into the web layer one
 * route at a time. Those rules now live in the application services beside the controllers, and this test says so
 * from the outside: the four routes that used to reach an adapter name an application service instead, and the
 * adapter types are not among their fields or constructor parameters. A field is checked as well as the
 * constructor because either one would be enough to call the adapter directly.
 */
class ControllerApplicationBoundaryTest {

    @Test
    void theFileRoutesReachTheSpoolOnlyThroughTheirApplicationService() {
        assertNamesNo(FileController.class, TransferSpool.class);
        assertNames(FileController.class, FileStreamService.class);

        assertNamesNo(AssetFileController.class, TransferSpool.class);
        assertNames(AssetFileController.class, FileStreamService.class);
    }

    @Test
    void theDockerWatchRoutesReachThePullRegistryOnlyThroughTheirApplicationService() {
        assertNamesNo(DockerController.class, DockerPullService.class, DockerPullRegistry.class);
        assertNames(DockerController.class, DockerPullApplicationService.class);
    }

    @Test
    void theOidcRoutesReachTheProviderAndVerifierOnlyThroughTheirApplicationService() {
        assertNamesNo(OidcController.class, OidcProviderClient.class, OidcTokenVerifier.class);
        assertNames(OidcController.class, OidcSignInService.class);
    }

    /** Every type the controller holds or takes: its field types and its constructor parameter types. */
    private static List<Class<?>> collaboratorsOf(Class<?> controller) {
        List<Class<?>> collaborators = new ArrayList<>();
        for (Field field : controller.getDeclaredFields()) {
            collaborators.add(field.getType());
        }
        for (Constructor<?> constructor : controller.getDeclaredConstructors()) {
            for (Class<?> parameter : constructor.getParameterTypes()) {
                collaborators.add(parameter);
            }
        }
        return collaborators;
    }

    private static void assertNamesNo(Class<?> controller, Class<?>... forbidden) {
        List<Class<?>> collaborators = collaboratorsOf(controller);
        for (Class<?> type : forbidden) {
            assertTrue(
                    collaborators.stream().noneMatch(type::isAssignableFrom),
                    controller.getSimpleName() + " still names " + type.getSimpleName()
                            + " among its collaborators, so the adapter is again the web layer's collaborator: "
                            + collaborators);
        }
    }

    private static void assertNames(Class<?> controller, Class<?> applicationService) {
        List<Class<?>> collaborators = collaboratorsOf(controller);
        assertTrue(
                collaborators.stream().anyMatch(applicationService::isAssignableFrom),
                controller.getSimpleName() + " no longer names " + applicationService.getSimpleName()
                        + ", so the operation it used to delegate has nowhere else to live: " + collaborators);
    }
}
