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
package com.lightningpom.system.controlplane.upgrade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The air-gapped channel: the package an operator dropped in the directory is the release.
 *
 * <p>This is the channel an install with no network has, and the one the precheck already reads, so it is
 * the shape most easy to get subtly wrong - a package whose signature is missing must still be found (the
 * precheck is what refuses it), while "newest" must be a version sort rather than a file-name sort.
 */
class LocalReleaseChannelTest {

    @TempDir
    Path dir;

    @Test
    void theNewestPackageIsTheHighestVersionNotTheLastFileName() throws Exception {
        write("lightningpom-agent-1.9.0.tar.gz", "older");
        write("lightningpom-agent-1.10.0.tar.gz", "newer");

        LocalReleaseChannel channel = new LocalReleaseChannel(dir);
        assertEquals("1.10.0", channel.latest("agent").orElseThrow().version());
    }

    @Test
    void anExactVersionIsAddressedAndItsSignatureIsCarried() throws Exception {
        write("lightningpom-control-plane-1.2.3.tar.gz", "bytes");
        Files.writeString(dir.resolve("lightningpom-control-plane-1.2.3.tar.gz.sig"), "c2ln");

        LocalReleaseChannel channel = new LocalReleaseChannel(dir);
        var info = channel.byVersion("platform", "1.2.3").orElseThrow();
        assertEquals("c2ln", info.signature());
        assertEquals(5, info.sizeBytes());
        assertFalse(info.sha256().isEmpty());
        assertTrue(info.downloadUrl().startsWith("file:"));
    }

    @Test
    void aPackageWithoutASignatureIsStillOffered() throws Exception {
        write("lightningpom-agent-2.0.0.tar.gz", "unsigned");

        LocalReleaseChannel channel = new LocalReleaseChannel(dir);
        assertEquals("2.0.0", channel.latest("agent").orElseThrow().version());
        assertEquals("", channel.latest("agent").orElseThrow().signature());
    }

    @Test
    void anUnknownComponentOrMissingDirectoryIsNotAnAnswer() {
        LocalReleaseChannel channel = new LocalReleaseChannel(dir.resolve("absent"));
        assertTrue(channel.latest("platform").isEmpty());
        assertTrue(channel.latest("nonsense").isEmpty());
    }

    private void write(String name, String body) throws Exception {
        Files.writeString(dir.resolve(name), body);
    }
}
