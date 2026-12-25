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
package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A release is only as trustworthy as the evidence it ships, and evidence is the first thing a
 * hand-maintained pipeline loses: the signature step gets commented out during a red run, the SBOM is
 * generated into a directory nobody uploads, the attestation is written but never verified. None of that
 * breaks a build, so nothing notices.
 *
 * <p>This holds the shape, not the bytes: one entry point that cannot be reordered by accident (the SBOM
 * must exist before the attestation hashes it, the packages must be signed before {@code --require-sha256}
 * can pass), the attestation signing through the one program that touches the private key, and the release
 * workflow calling that entry point rather than re-implementing it. The checks are textual on purpose -
 * the alternative is a YAML parser for two CI surfaces and a shell interpreter for four scripts, and both
 * would still be checking the same strings.
 */
class ReleaseEvidenceInventoryTest {

    @Test
    void everyReleaseScriptExistsAndIsExecutable() {
        List<String> problems = new ArrayList<>();
        for (String script : List.of("tools/sbom.sh", "tools/release-attest.sh", "tools/release-batch.sh")) {
            Path path = root().resolve(script);
            if (!Files.isRegularFile(path)) {
                problems.add(script + " is missing");
            } else if (!Files.isExecutable(path)) {
                problems.add(script + " is not executable");
            }
        }
        assertTrue(problems.isEmpty(), "the release evidence has no producer: " + problems);
    }

    /**
     * The batch script is the only place the order lives, so it has to name every step and ask the
     * verifier for both halves of the check. A release that verifies the signature but not the
     * attestation publishes packages whose commit nobody can prove, which is the gap this closes.
     */
    @Test
    void theBatchScriptRunsEveryStepAndVerifiesBothHalves() throws IOException {
        String batch = read("tools/release-batch.sh");
        List<String> problems = new ArrayList<>();
        for (String step : List.of("tools/sbom.sh", "tools/release-attest.sh", "tools/release-sign.sh")) {
            if (!batch.contains(step)) {
                problems.add("release-batch.sh never runs " + step);
            }
        }
        if (!batch.contains("tools/release-verify.sh")) {
            problems.add("release-batch.sh never verifies what it signed");
        }
        if (!batch.contains("--require-sha256")) {
            problems.add("release-batch.sh does not require the sha256 sidecar");
        }
        if (!batch.contains("--require-attestation")) {
            problems.add("release-batch.sh does not require the attestation");
        }
        assertTrue(problems.isEmpty(), "the release entry point does not close its own loop: " + problems);
    }

    /**
     * The private key touches exactly one program. An attestation that signed itself with its own openssl
     * call would be a second definition of "a signature", and the day the two drift is the day an upgrade
     * dies on a machine far away.
     */
    @Test
    void theAttestationIsSignedByTheOneSigningProgram() throws IOException {
        String attest = read("tools/release-attest.sh");
        List<String> problems = new ArrayList<>();
        if (!attest.contains("tools/release-sign.sh")) {
            problems.add("release-attest.sh does not delegate the signature to release-sign.sh");
        }
        if (attest.contains("pkeyutl -sign")) {
            problems.add("release-attest.sh signs the document itself instead of reusing release-sign.sh");
        }
        if (!attest.contains("rev-parse HEAD")) {
            problems.add("release-attest.sh does not read the commit it attests");
        }
        if (!attest.contains("status --porcelain")) {
            problems.add("release-attest.sh does not look at the working tree, so a dirty build can pass");
        }
        assertTrue(problems.isEmpty(), "the attestation cannot name its own source: " + problems);
    }

    @Test
    void theVerifierCanRequireTheAttestation() throws IOException {
        String verify = read("tools/release-verify.sh");
        List<String> problems = new ArrayList<>();
        if (!verify.contains("--require-attestation")) {
            problems.add("release-verify.sh does not parse --require-attestation");
        }
        if (!verify.contains("attestation.json.sig")) {
            problems.add("release-verify.sh never checks the attestation's signature");
        }
        if (!verify.contains("source.commit") && !verify.contains("source.get(\"commit\")")) {
            problems.add("release-verify.sh never reads the attested commit");
        }
        assertTrue(problems.isEmpty(), "the verifier cannot hold the evidence it is given: " + problems);
    }

    /**
     * The workflow is a caller, not a second implementation: one command builds, attests, signs and
     * verifies, and the artifact upload takes the directory that command approved. A workflow that grew
     * its own openssl call would be the place the release silently stops matching its evidence.
     */
    @Test
    void theReleaseWorkflowCallsTheEntryPointAndSignsWithASecret() throws IOException {
        String workflow = read(".github/workflows/release.yml");
        List<String> problems = new ArrayList<>();
        if (!workflow.contains("bash tools/release-batch.sh")) {
            problems.add("the release workflow does not run tools/release-batch.sh");
        }
        if (workflow.contains("tools/release-sign.sh")) {
            problems.add("the release workflow signs by hand instead of through the entry point");
        }
        if (!workflow.contains("secrets.RELEASE_SIGNING_KEY")) {
            problems.add("the release workflow has no signing key from secrets - a generated one is not a release");
        }
        if (!workflow.contains("tags:")) {
            problems.add("the release workflow is not tag-triggered, so a release is still a manual build");
        }
        if (!workflow.contains("dist/*")) {
            problems.add("the release workflow does not upload the directory the verifier approved");
        }
        assertTrue(problems.isEmpty(), "the release pipeline does not delegate to the entry point: " + problems);
    }

    private static String read(String relative) throws IOException {
        Path path = root().resolve(relative);
        if (!Files.isRegularFile(path)) {
            throw new IOException("no such file: " + relative);
        }
        return Files.readString(path);
    }

    /** Same resolution as the other inventories: the module's working directory is the repository root. */
    private static Path root() {
        Path here = Path.of(System.getProperty("user.dir"));
        if (Files.isDirectory(here.resolve("next-archtests"))) {
            return here;
        }
        if (here.getParent() != null && Files.isDirectory(here.getParent().resolve("next-archtests"))) {
            return here.getParent();
        }
        throw new UncheckedIOException(new IOException("cannot find the repository root from " + here));
    }
}
