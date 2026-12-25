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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * The build-session frames as a contract: what a control plane may ask, what a runner may answer, and the
 * two path segments a runner turns into a workspace directory.
 *
 * <p>The workspace fields are the ones this suite measures hardest: configId and buildNo become directories
 * on the build machine, so a shape that is not a plain UUID or a positive number is refused here, before any
 * runner sees it. The credential record's redaction is measured too - a log line that printed the request
 * must not be able to print the secret.
 */
class BuildProtocolTest {

    private static final String CONFIG_ID = "3f2b8c1e-9d4a-4e7f-8a1b-2c3d4e5f6a7b";

    private static BuildOpen open(String url, String branch, BuildAuth auth) {
        return new BuildOpen("r1", CONFIG_ID, 7, url, branch, auth, "mvn -B verify", BuildOpen.DEFAULT_TIMEOUT_MILLIS);
    }

    @Test
    void anOpenCarriesTheWorkspaceAndTheCommand() {
        BuildOpen frame = open("https://git.example.com/team/app.git", "main", null);
        assertEquals("r1", frame.requestId());
        assertEquals(CONFIG_ID, frame.configId());
        assertEquals(7, frame.buildNo());
        assertEquals("mvn -B verify", frame.buildCommand());
        assertEquals(BuildOpen.DEFAULT_TIMEOUT_MILLIS, frame.timeoutMillis());
        assertNull(frame.auth(), "a public repository travels without a credential");
    }

    @Test
    void aConfigIdMustBeAPlainUuidBecauseItBecomesADirectory() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildOpen("r1", "../escape", 1, "https://h/p", "main", null, "true", 60_000));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildOpen(
                        "r1", "3f2b8c1e9d4a4e7f8a1b2c3d4e5f6a7b", 1, "https://h/p", "main", null, "true", 60_000));
    }

    @Test
    void aBuildNoStartsAtOneBecauseItBecomesADirectory() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildOpen("r1", CONFIG_ID, 0, "https://h/p", "main", null, "true", 60_000));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildOpen("r1", CONFIG_ID, -3, "https://h/p", "main", null, "true", 60_000));
    }

    @Test
    void aRepositoryUrlIsAnHttpsOrSshSpellingWithoutControlCharacters() {
        assertThrows(IllegalArgumentException.class, () -> open("file:///etc/passwd", "main", null));
        assertThrows(IllegalArgumentException.class, () -> open("http://h/p", "main", null));
        assertThrows(IllegalArgumentException.class, () -> open("https://h/p\n", "main", null));
        assertThrows(IllegalArgumentException.class, () -> open("https://h/" + "p".repeat(512), "main", null));
        assertThrows(
                IllegalArgumentException.class,
                () -> open("https://u:p@h/p", "main", null),
                "the row is where a secret lives; a url that carries one would reach git as an argument");
        assertThrows(IllegalArgumentException.class, () -> open("https://u@h/p", "main", null));
        assertEquals("ssh://git@h/p", open("ssh://git@h/p", "main", null).repositoryUrl());
        assertEquals("git@h:p", open("git@h:p", "main", null).repositoryUrl());
    }

    @Test
    void aBranchIsAReferenceNameNotAnArgument() {
        assertThrows(IllegalArgumentException.class, () -> open("https://h/p", "-oProxyCommand=x", null));
        assertThrows(IllegalArgumentException.class, () -> open("https://h/p", "main branch", null));
        assertThrows(IllegalArgumentException.class, () -> open("https://h/p", "", null));
        assertThrows(IllegalArgumentException.class, () -> open("https://h/p", "b".repeat(129), null));
        assertEquals("release/1.x", open("https://h/p", "release/1.x", null).branch());
    }

    @Test
    void aTimeoutIsBoundedByADayAndASecond() {
        assertEquals(1_000, BuildOpen.MIN_TIMEOUT_MILLIS);
        assertEquals(24L * 60 * 60 * 1000, BuildOpen.MAX_TIMEOUT_MILLIS);
        assertEquals(30L * 60 * 1000, BuildOpen.DEFAULT_TIMEOUT_MILLIS);
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildOpen("r1", CONFIG_ID, 1, "https://h/p", "main", null, "true", 999));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildOpen(
                        "r1", CONFIG_ID, 1, "https://h/p", "main", null, "true", BuildOpen.MAX_TIMEOUT_MILLIS + 1));
    }

    @Test
    void aBuildCommandIsBoundedLikeTheScriptBody() {
        assertEquals(65_536, BuildOpen.MAX_COMMAND_CHARS);
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildOpen("r1", CONFIG_ID, 1, "https://h/p", "main", null, " ", 60_000));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildOpen("r1", CONFIG_ID, 1, "https://h/p", "main", null, "x".repeat(65_537), 60_000));
    }

    @Test
    void anAuthCarriesExactlyOneSecretAndRedactsIt() {
        assertThrows(IllegalArgumentException.class, () -> new BuildAuth(" ", "p", null));
        assertThrows(IllegalArgumentException.class, () -> new BuildAuth("u", null, null));
        assertThrows(IllegalArgumentException.class, () -> new BuildAuth("u", "", ""));
        assertThrows(IllegalArgumentException.class, () -> new BuildAuth("u", "p", "k"));
        BuildAuth password = new BuildAuth("u", "s3cret", null);
        BuildAuth key = new BuildAuth("u", null, "-----BEGIN KEY-----");
        assertFalse(password.toString().contains("s3cret"), "a printed request must not print the secret");
        assertFalse(key.toString().contains("BEGIN KEY"), "a printed request must not print the key");
        assertTrue(password.toString().contains("u"));
    }

    @Test
    void aLogChunkNumbersFromOneAndStaysUnderTheFrameBudget() {
        assertEquals(16_000, BuildLogChunk.MAX_TEXT_CHARS);
        assertThrows(IllegalArgumentException.class, () -> new BuildLogChunk("r1", 0, BuildLogStream.STDOUT, "x"));
        assertThrows(IllegalArgumentException.class, () -> new BuildLogChunk("r1", 1, BuildLogStream.STDOUT, ""));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildLogChunk("r1", 1, BuildLogStream.STDOUT, "x".repeat(16_001)));
        assertThrows(NullPointerException.class, () -> new BuildLogChunk("r1", 1, null, "x"));
        BuildLogChunk chunk = new BuildLogChunk("r1", 1, BuildLogStream.STDERR, "line");
        assertEquals(BuildLogStream.STDERR, chunk.stream());
    }

    @Test
    void anEndSeparatesTheCommandsExitFromThePlatformsReason() {
        BuildEnd exited = new BuildEnd("r1", 3, null, false);
        assertEquals(3, exited.exitCode());
        assertNull(exited.failed());
        BuildEnd failed = new BuildEnd("r1", null, "GIT_FAILED", true);
        assertNull(failed.exitCode());
        assertTrue(failed.logTruncated());
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildEnd("r1", 3, "CANCELLED", false),
                "a platform failure and a command exit are different facts and never share one frame");
        assertThrows(IllegalArgumentException.class, () -> new BuildEnd("r1", null, " ", false));
        assertNull(
                new BuildEnd("r1", null, null, false).exitCode(),
                "a cancel before the process started reports no code");
    }

    @Test
    void anEndCarriesTheCommitItBuiltOrFound() {
        String sha = "0123456789abcdef0123456789abcdef01234567";
        BuildEnd built = new BuildEnd("r1", 0, null, false, sha, false);
        assertEquals(sha, built.commitSha());
        assertFalse(built.skipped());

        BuildEnd skipped = new BuildEnd("r1", null, null, false, sha, true);
        assertTrue(skipped.skipped(), "a skipped build is its own terminal, not a failure");
        assertNull(skipped.failed());
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildEnd("r1", null, null, false, null, true),
                "a skipped answer without the commit it found already built cannot be read");
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildEnd("r1", 0, null, false, null, true),
                "a skip ran no command, so an exit code would be invented");
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildEnd("r1", null, "CANCELLED", false, sha, true),
                "a cancel is not a skip");
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildEnd("r1", 0, null, false, "ABCDEF", false),
                "a commit is lower-case hex, not whatever a caller typed");
    }

    @Test
    void anOpenNamesTheCommitOnlyWhenTheConfigurationAsksToSkipUnchangedHeads() {
        String sha = "0123456789abcdef0123456789abcdef01234567";
        BuildOpen withExpected = new BuildOpen("r1", CONFIG_ID, 1, "https://h/p", "main", null, "true", 60_000, sha);
        assertEquals(sha, withExpected.expectedCommit());
        assertNull(
                new BuildOpen("r1", CONFIG_ID, 1, "https://h/p", "main", null, "true", 60_000).expectedCommit(),
                "the pre-skip shape stays a null expected commit, not a default");
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildOpen("r1", CONFIG_ID, 1, "https://h/p", "main", null, "true", 60_000, "main"),
                "the expected commit is an object name, not a ref");
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildOpen("r1", CONFIG_ID, 1, "https://h/p", "main", null, "true", 60_000, "a".repeat(41)));
    }

    @Test
    void anOpenCarriesTheArtifactWindowOrTheOldShapeSaysNone() {
        BuildOpen windowed = new BuildOpen(
                "r1",
                CONFIG_ID,
                1,
                "https://h/p",
                "main",
                null,
                "true",
                60_000,
                null,
                List.of("target/app.jar", "dist"),
                14);
        assertEquals(List.of("target/app.jar", "dist"), windowed.artifactPaths());
        assertEquals(14, windowed.retentionDays());

        BuildOpen old = new BuildOpen("r1", CONFIG_ID, 1, "https://h/p", "main", null, "true", 60_000);
        assertEquals(List.of(), old.artifactPaths(), "the earlier shape collects nothing");
        assertEquals(0, old.retentionDays(), "and prunes nothing");

        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildOpen(
                        "r1",
                        CONFIG_ID,
                        1,
                        "https://h/p",
                        "main",
                        null,
                        "true",
                        60_000,
                        null,
                        List.of("/etc/passwd"),
                        14));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildOpen(
                        "r1", CONFIG_ID, 1, "https://h/p", "main", null, "true", 60_000, null, List.of("../dist"), 14));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildOpen(
                        "r1",
                        CONFIG_ID,
                        1,
                        "https://h/p",
                        "main",
                        null,
                        "true",
                        60_000,
                        null,
                        IntStream.rangeClosed(0, BuildOpen.MAX_ARTIFACTS)
                                .mapToObj(i -> "f" + i)
                                .toList(),
                        14));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildOpen(
                        "r1",
                        CONFIG_ID,
                        1,
                        "https://h/p",
                        "main",
                        null,
                        "true",
                        60_000,
                        null,
                        List.of("dist"),
                        BuildOpen.MAX_RETENTION_DAYS + 1));
    }

    @Test
    void aCancelNamesOneRequest() {
        assertThrows(NullPointerException.class, () -> new BuildCancel(null));
        assertThrows(IllegalArgumentException.class, () -> new BuildCancel(" "));
        assertEquals("r1", new BuildCancel("r1").requestId());
    }

    @Test
    void theBuildCodesAreFortyThreeThroughFortySix() {
        assertEquals(43, MsgType.BUILD_OPEN.code());
        assertEquals(44, MsgType.BUILD_LOG_CHUNK.code());
        assertEquals(45, MsgType.BUILD_END.code());
        assertEquals(46, MsgType.BUILD_CANCEL.code());
        assertEquals(MsgType.BUILD_OPEN, MsgType.fromCode(43));
        assertEquals(MsgType.BUILD_CANCEL, MsgType.fromCode(46));
    }
}
