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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.usecase.DeleteAssetWithTerminalsUseCase;
import com.lightningpom.asset.core.usecase.GetServiceRuntimeUseCase;
import com.lightningpom.asset.core.usecase.ReadServiceRuntimeUseCase;
import com.lightningpom.core.terminal.TerminalSessionCloser;
import com.lightningpom.pipeline.controlplane.controller.PipelineRunController;
import com.lightningpom.pipeline.core.usecase.ReadPipelineRerunSourceUseCase;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The three routes that used to reach past the use-case layer, pinned so they cannot reach back.
 *
 * <p>None of them was exploitable: the tenant scoping held, because the tenant came from the caller even when
 * the read did not. What each of them did was skip the layer that carries the authorization, which is a drift
 * waiting to happen rather than a hole today. The wiring is the cheapest place to say so: a route that names
 * the port again is a route that can call it again.
 */
class ControllerUseCaseBoundaryTest {

    @Test
    void theAssetRouteClosesItsTerminalsThroughTheUseCase() {
        List<Class<?>> parameters = constructorParameters(AssetController.class);

        assertFalse(
                parameters.contains(TerminalSessionCloser.class),
                "the asset route must not hold the terminal port; the use case owns the close and the order");
        assertTrue(
                parameters.contains(DeleteAssetWithTerminalsUseCase.class),
                "the route asks the use case that removes the row and closes the sessions");
    }

    @Test
    void theServiceRouteReadsTheRuntimeMirrorThroughTheUseCase() {
        List<Class<?>> parameters = constructorParameters(ServiceController.class);

        assertFalse(
                parameters.contains(GetServiceRuntimeUseCase.class),
                "that use case takes the tenant as an argument, and a tenant read out of a row is not the"
                        + " caller's tenant");
        assertTrue(
                parameters.contains(ReadServiceRuntimeUseCase.class),
                "the mirror is read in the tenant the caller stands in");
    }

    @Test
    void thePipelineRouteReadsItsRerunSourceThroughTheUseCase() {
        assertTrue(
                constructorParameters(PipelineRunController.class).contains(ReadPipelineRerunSourceUseCase.class),
                "the run a rerun starts from is read where the authorization is");
    }

    private static List<Class<?>> constructorParameters(Class<?> controller) {
        return List.of(Arrays.stream(controller.getConstructors())
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(controller.getName() + " has no constructor"))
                .getParameterTypes());
    }
}
