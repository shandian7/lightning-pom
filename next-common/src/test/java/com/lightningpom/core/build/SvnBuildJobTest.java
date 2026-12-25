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
package com.lightningpom.core.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.port.BuildDaemon;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SvnBuildJobTest {

    private static final String CONFIG_ID = UUID.randomUUID().toString();

    @Test
    void aPasswordJobNeedsOnlyTheUrlAndTheCommand() {
        SvnBuildJob job = job("svn://svn.example.com/repo", "42", "u", "s3cret", null);

        assertEquals("42", job.effectiveRevision());
        assertEquals(0, job.retentionDays());
        assertFalse(job.toString().contains("s3cret"), "the password is not in a printed job");
        assertNull(job.expectedRevision());
    }

    @Test
    void aBlankRevisionMeansHeadAndAPrivateKeyIsTheOtherSecret() {
        SvnBuildJob job = job("https://svn.example.com/repo", "", "u", null, "key");
        assertEquals("HEAD", job.effectiveRevision());

        SvnBuildJob publicJob = job("svn+ssh://u@svn.example.com/repo", "HEAD", null, null, null);
        assertEquals("HEAD", publicJob.effectiveRevision());
    }

    @Test
    void theWorkspaceNamesAndTheUrlAreRefusedBeforeAnythingRuns() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnBuildJob("../escape", 1, "svn://host/repo", null, null, null, null, "true", 60_000));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnBuildJob(CONFIG_ID, 0, "svn://host/repo", null, null, null, null, "true", 60_000));
        assertThrows(IllegalArgumentException.class, () -> job("file:///repo", null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> job("https://u:p@host/repo", null, "u", "p", null));
    }

    @Test
    void theRevisionAndTheSecretsAreBounded() {
        assertThrows(IllegalArgumentException.class, () -> job("svn://host/repo", "main", null, null, null));
        assertThrows(IllegalArgumentException.class, () -> job("svn://host/repo", "1".repeat(19), null, null, null));
        assertThrows(IllegalArgumentException.class, () -> job("svn://host/repo", null, "u", "p", "key"));
        assertThrows(IllegalArgumentException.class, () -> job("svn://host/repo", null, null, "p", null));
    }

    @Test
    void theCommandTimeoutArtifactsAndRetentionKeepTheirCeilings() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnBuildJob(CONFIG_ID, 1, "svn://host/repo", null, null, null, null, " ", 60_000));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnBuildJob(CONFIG_ID, 1, "svn://host/repo", null, null, null, null, "x", 999));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnBuildJob(
                        CONFIG_ID,
                        1,
                        "svn://host/repo",
                        null,
                        null,
                        null,
                        null,
                        "x",
                        SvnBuildJob.MAX_TIMEOUT_MILLIS + 1));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnBuildJob(
                        CONFIG_ID,
                        1,
                        "svn://host/repo",
                        null,
                        null,
                        null,
                        null,
                        "x",
                        60_000,
                        null,
                        List.of("/etc/passwd"),
                        14));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnBuildJob(
                        CONFIG_ID,
                        1,
                        "svn://host/repo",
                        null,
                        null,
                        null,
                        null,
                        "x",
                        60_000,
                        null,
                        List.of("a", "b", "c", "d", "e", "f", "g", "h", "i"),
                        14));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnBuildJob(
                        CONFIG_ID,
                        1,
                        "svn://host/repo",
                        null,
                        null,
                        null,
                        null,
                        "x",
                        60_000,
                        null,
                        List.of("dist"),
                        SvnBuildJob.MAX_RETENTION_DAYS + 1));
    }

    @Test
    void thePortsDefaultRefusesSvnInsteadOfPretendingToRunIt() {
        BuildDaemon shellOnly = (job, output, cancelled) -> BuildOutcome.exited(0, null);
        assertFalse(shellOnly.supportsSvn());
        assertThrows(
                BuildFailedException.class,
                () -> shellOnly.runSvn(
                        job("svn://host/repo", null, null, null, null), (stream, text) -> {}, () -> false));
        assertThrows(
                BuildFailedException.class,
                () -> shellOnly.svnRevision(new SvnInfoJob("svn://host/repo", null, null, null, null, null, 10_000)));
    }

    @Test
    void theTrustAnchorIsBoundedAndNeverPrintedWhole() {
        String pem = "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n";
        SvnBuildJob job = new SvnBuildJob(
                CONFIG_ID,
                1,
                "https://svn.example.com/repo",
                null,
                null,
                null,
                null,
                "true",
                60_000,
                null,
                List.of(),
                0,
                null,
                pem);

        assertEquals(pem, job.trustAnchor());
        assertTrue(job.toString().contains("trustAnchor=configured"));
        assertFalse(job.toString().contains("BEGIN CERTIFICATE"), "the PEM is not printed whole");
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnBuildJob(
                        CONFIG_ID,
                        1,
                        "https://svn.example.com/repo",
                        null,
                        null,
                        null,
                        null,
                        "true",
                        60_000,
                        null,
                        List.of(),
                        0,
                        null,
                        "x".repeat(SvnBuildJob.MAX_TRUST_ANCHOR_CHARS + 1)));
    }

    private static SvnBuildJob job(String url, String revision, String username, String password, String privateKey) {
        return new SvnBuildJob(
                CONFIG_ID,
                1,
                url,
                revision,
                username,
                password,
                privateKey,
                "mvn -B package",
                60_000,
                null,
                List.of(),
                0);
    }
}
