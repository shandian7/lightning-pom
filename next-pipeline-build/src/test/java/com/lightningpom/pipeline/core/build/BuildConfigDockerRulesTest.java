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
package com.lightningpom.pipeline.core.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildType;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The two shapes one configuration can have, and the rule that keeps a row from being a half of each.
 *
 * <p>A shell build has a command and no image; a container build has a Dockerfile and a tag and no command.
 * The pair is enforced where the row is constructed rather than only in the screen that writes it: a row the
 * runner could not execute is not a configuration, it is a mistake with a timestamp.
 */
class BuildConfigDockerRulesTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final UUID REPOSITORY = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-11-14T10:00:00Z");

    private static BuildConfig docker(String dockerfile, String imageTag) {
        return new BuildConfig(
                UUID.randomUUID(),
                TENANT,
                "app-image",
                REPOSITORY,
                "main",
                null,
                BuildType.DOCKER,
                dockerfile,
                imageTag,
                List.of("target/app.jar"),
                14,
                NOW,
                "owner",
                NOW,
                "owner");
    }

    @Test
    void aContainerBuildNeedsATagAndCarriesNoCommand() {
        BuildConfig config = docker("docker/Dockerfile", "team/app:1.2");

        assertEquals(BuildType.DOCKER, config.type());
        assertEquals("docker/Dockerfile", config.dockerfile());
        assertEquals("team/app:1.2", config.imageTag());
        assertNull(config.buildCommand(), "a container build's executor is the engine, not a shell command");
    }

    @Test
    void aBlankDockerfileMeansTheConventionalNameRatherThanAnyFile() {
        assertEquals(BuildConfig.DEFAULT_DOCKERFILE, docker(" ", "team/app").dockerfile());
    }

    @Test
    void aDockerfileLeavingTheWorkspaceIsNotAConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> docker("/etc/Dockerfile", "team/app"));
        assertThrows(IllegalArgumentException.class, () -> docker("../Dockerfile", "team/app"));
        assertThrows(IllegalArgumentException.class, () -> docker("docker/../../Dockerfile", "team/app"));
    }

    @Test
    void anImageTagIsAReferenceAndIsRequired() {
        assertThrows(IllegalArgumentException.class, () -> docker("Dockerfile", null));
        assertThrows(IllegalArgumentException.class, () -> docker("Dockerfile", " "));
        assertThrows(IllegalArgumentException.class, () -> docker("Dockerfile", "Team/App"));
        assertThrows(IllegalArgumentException.class, () -> docker("Dockerfile", "team/app:bad tag"));
    }

    @Test
    void aShellBuildRefusesTheContainerFieldsRatherThanStoringThemUnused() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildConfig(
                        UUID.randomUUID(),
                        TENANT,
                        "app",
                        REPOSITORY,
                        "main",
                        "mvn -B package",
                        BuildType.SHELL,
                        "Dockerfile",
                        "team/app",
                        List.of("target/app.jar"),
                        14,
                        NOW,
                        "owner",
                        NOW,
                        "owner"),
                "a shell build with a tag would read as a container build that never runs one");
    }

    @Test
    void aShellBuildWithoutACommandIsRefused() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildConfig(
                        UUID.randomUUID(),
                        TENANT,
                        "app",
                        REPOSITORY,
                        "main",
                        "",
                        List.of("target/app.jar"),
                        14,
                        NOW,
                        "owner",
                        NOW,
                        "owner"));
    }
}
