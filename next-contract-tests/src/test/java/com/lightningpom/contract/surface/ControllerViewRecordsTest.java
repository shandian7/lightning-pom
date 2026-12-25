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
package com.lightningpom.contract.surface;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The controller view records are their own JSON contract: renaming a component silently renames a field.
 * This is the split-service continuation of the Stage-4 deferred {@code ControllerViewRecordsTest}; the
 * records now live in four service jars, so reflection freezes the serialized names without giving one
 * module a compile-time dependency on another service's controllers.
 */
class ControllerViewRecordsTest {

    @Test
    void controllerView1() {
        assertComponents(
                "com.lightningpom.observability.controlplane.controller.AgentController$AgentView",
                "id",
                "name",
                "publicKeyFingerprint",
                "agentVersion",
                "enrolledAtEpochMillis",
                "lastSeenAtEpochMillis",
                "revokedAtEpochMillis",
                "versionMatches");
    }

    @Test
    void controllerView2() {
        assertComponents(
                "com.lightningpom.asset.controlplane.controller.AssetController$AssetView",
                "id",
                "name",
                "host",
                "port",
                "username",
                "authType",
                "hostKeyFingerprint",
                "remark",
                "createdAtEpochMillis",
                "updatedAtEpochMillis");
    }

    @Test
    void controllerView3() {
        assertComponents(
                "com.lightningpom.asset.controlplane.controller.AssetController$ProbeView",
                "hostKeyFingerprint",
                "pinnedNow");
    }

    @Test
    void controllerView4() {
        assertComponents(
                "com.lightningpom.asset.controlplane.controller.AssetController$TerminalTicketView",
                "ticket",
                "expiresAtEpochMillis",
                "wsPath");
    }

    @Test
    void controllerView5() {
        assertComponents(
                "com.lightningpom.asset.controlplane.controller.TransferController$TransferView",
                "transferId",
                "direction",
                "state",
                "pathDigest",
                "sizeBytes",
                "bytesTransferred",
                "sha256",
                "openedAtEpochMillis",
                "updatedAtEpochMillis",
                "progressAtEpochMillis",
                "detail");
    }

    @Test
    void controllerView6() {
        assertComponents(
                "com.lightningpom.asset.controlplane.controller.ScriptView",
                "id",
                "name",
                "description",
                "body",
                "kind",
                "defaultArgs",
                "createdAtEpochMillis",
                "createdBy",
                "createdByName",
                "updatedAtEpochMillis",
                "updatedBy",
                "updatedByName");
    }

    @Test
    void controllerView7() {
        assertComponents(
                "com.lightningpom.asset.controlplane.controller.ContainerView",
                "id",
                "name",
                "image",
                "state",
                "status");
    }

    @Test
    void controllerView8() {
        assertComponents(
                "com.lightningpom.asset.controlplane.controller.ImageView",
                "id",
                "repoTags",
                "sizeBytes",
                "createdEpochSeconds");
    }

    @Test
    void controllerView9() {
        assertComponents("com.lightningpom.asset.controlplane.controller.NetworkView", "id", "name", "driver", "scope");
    }

    @Test
    void controllerView10() {
        assertComponents(
                "com.lightningpom.identity.controlplane.controller.UserController$OidcBinding", "userId", "issuer");
    }

    static void assertComponents(String className, String... expected) {
        try {
            Class<?> type = Class.forName(className);
            assertTrue(type.isRecord(), className + " is not a record any more");
            Set<String> names = Arrays.stream(type.getRecordComponents())
                    .map(component -> component.getName())
                    .collect(Collectors.toSet());
            assertEquals(
                    Set.of(expected),
                    names,
                    className + " JSON fields moved; the replay fixtures and the console would see a different shape");
        } catch (ClassNotFoundException missing) {
            throw new AssertionError("the view record moved to another module: " + className, missing);
        }
    }
}
