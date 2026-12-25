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
package com.lightningpom.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The container-build frame as a contract.
 *
 * <p>Its two payload fields are the ones this suite measures hardest. {@code dockerfile} is joined to the
 * cloned workspace on the runner, so an absolute path or a traversal would read a file the operator never
 * reviewed; {@code imageTag} is what the runner tags and what a later push names, so it is a Docker reference
 * and not free text. The credential travels like the shell frame's: one field, redacted {@code toString}.
 */
class DockerBuildProtocolTest {

    private static final String CONFIG_ID = "3f2b8c1e-9d4a-4e7f-8a1b-2c3d4e5f6a7b";

    private static DockerBuildOpen open(String dockerfile, String imageTag) {
        return new DockerBuildOpen(
                "r1",
                CONFIG_ID,
                7,
                "https://git.example.com/team/app.git",
                "main",
                null,
                dockerfile,
                imageTag,
                DockerBuildOpen.DEFAULT_TIMEOUT_MILLIS);
    }

    @Test
    void anOpenCarriesTheWorkspaceTheDockerfileAndTheTag() {
        DockerBuildOpen frame = open("docker/Dockerfile", "team/app:1.2");

        assertEquals("r1", frame.requestId());
        assertEquals(CONFIG_ID, frame.configId());
        assertEquals(7, frame.buildNo());
        assertEquals("docker/Dockerfile", frame.dockerfile());
        assertEquals("team/app:1.2", frame.imageTag());
        assertNull(frame.auth(), "a public repository travels without a credential");
    }

    @Test
    void aDockerfileIsRelativeToTheWorkspaceAndTraversalFree() {
        assertThrows(IllegalArgumentException.class, () -> open("/etc/Dockerfile", "team/app"));
        assertThrows(IllegalArgumentException.class, () -> open("../Dockerfile", "team/app"));
        assertThrows(IllegalArgumentException.class, () -> open("docker/../../Dockerfile", "team/app"));
        assertThrows(IllegalArgumentException.class, () -> open("", "team/app"));
    }

    @Test
    void anImageTagIsADockerReferenceNotFreeText() {
        assertEquals("team/app", open("Dockerfile", "team/app").imageTag());
        assertEquals("team/app:latest", open("Dockerfile", "team/app:latest").imageTag());

        assertThrows(
                IllegalArgumentException.class, () -> open("Dockerfile", "Team/App"), "upper case is not a reference");
        assertThrows(IllegalArgumentException.class, () -> open("Dockerfile", "team/app !"), "spaces are refused");
        assertThrows(IllegalArgumentException.class, () -> open("Dockerfile", "team/app:bad tag"));
        assertThrows(
                IllegalArgumentException.class, () -> open("Dockerfile", ""), "a build without a tag names nothing");
    }

    @Test
    void aRepositoryUrlCarriesNoCredentialAndTheSameSpellingsAsTheShellFrame() {
        DockerBuildOpen ssh =
                new DockerBuildOpen("r1", CONFIG_ID, 1, "ssh://git@h/p", "main", null, "Dockerfile", "t/a", 60_000);
        assertEquals("ssh://git@h/p", ssh.repositoryUrl());
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerBuildOpen(
                        "r1", CONFIG_ID, 1, "https://user:pass@h/p", "main", null, "Dockerfile", "t/a", 60_000),
                "a credential in the URL would reach git as an argument and ps");
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerBuildOpen(
                        "r1", CONFIG_ID, 1, "file:///etc", "main", null, "Dockerfile", "t/a", 60_000));
    }

    @Test
    void aPushCarriesBothAHostAndACredentialOrNeither() {
        DockerPullAuth auth = new DockerPullAuth("robot", "token");
        DockerBuildOpen push = new DockerBuildOpen(
                "r1",
                CONFIG_ID,
                1,
                "https://h/p",
                "main",
                null,
                "Dockerfile",
                "t/a",
                60_000,
                "registry.example.com",
                auth);
        assertEquals("registry.example.com", push.pushRegistryHost());
        assertEquals("robot", push.pushAuth().username());

        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerBuildOpen(
                        "r1",
                        CONFIG_ID,
                        1,
                        "https://h/p",
                        "main",
                        null,
                        "Dockerfile",
                        "t/a",
                        60_000,
                        "registry.example.com",
                        null),
                "a host without its credential would make the runner guess which secret to use");
    }

    @Test
    void theTimeoutIsTheSameDayAsTheShellFrame() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerBuildOpen("r1", CONFIG_ID, 1, "https://h/p", "main", null, "Dockerfile", "t/a", 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerBuildOpen(
                        "r1",
                        CONFIG_ID,
                        1,
                        "https://h/p",
                        "main",
                        null,
                        "Dockerfile",
                        "t/a",
                        DockerBuildOpen.MAX_TIMEOUT_MILLIS + 1));
    }

    @Test
    void theSkipRuleRidesTheSameFieldAsTheShellFrame() {
        String sha = "0123456789abcdef0123456789abcdef01234567";
        DockerBuildOpen withExpected = new DockerBuildOpen(
                "r1", CONFIG_ID, 1, "https://h/p", "main", null, "Dockerfile", "t/a", 60_000, null, null, sha);
        assertEquals(sha, withExpected.expectedCommit());
        assertNull(
                new DockerBuildOpen(
                                "r1",
                                CONFIG_ID,
                                1,
                                "https://h/p",
                                "main",
                                null,
                                "Dockerfile",
                                "t/a",
                                60_000,
                                null,
                                null)
                        .expectedCommit(),
                "the push shape without a skip rule stays null");
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerBuildOpen(
                        "r1",
                        CONFIG_ID,
                        1,
                        "https://h/p",
                        "main",
                        null,
                        "Dockerfile",
                        "t/a",
                        60_000,
                        null,
                        null,
                        "HEAD"));
    }

    @Test
    void theArtifactWindowIsTheShellFramesWindow() {
        DockerBuildOpen windowed = new DockerBuildOpen(
                "r1",
                CONFIG_ID,
                1,
                "https://h/p",
                "main",
                null,
                "Dockerfile",
                "t/a",
                60_000,
                null,
                null,
                null,
                List.of("target/app.jar"),
                30);
        assertEquals(List.of("target/app.jar"), windowed.artifactPaths());
        assertEquals(30, windowed.retentionDays());
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerBuildOpen(
                        "r1",
                        CONFIG_ID,
                        1,
                        "https://h/p",
                        "main",
                        null,
                        "Dockerfile",
                        "t/a",
                        60_000,
                        null,
                        null,
                        null,
                        List.of("dist"),
                        366));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerBuildOpen(
                        "r1",
                        CONFIG_ID,
                        1,
                        "https://h/p",
                        "main",
                        null,
                        "Dockerfile",
                        "t/a",
                        60_000,
                        null,
                        null,
                        null,
                        List.of("../dist"),
                        30));
    }
}
