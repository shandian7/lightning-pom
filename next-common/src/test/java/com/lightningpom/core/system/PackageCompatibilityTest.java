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
package com.lightningpom.core.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.ProtocolVersion;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;

/**
 * The declaration a package carries about the peers it can live with. The archive walk exists because the
 * answer has to travel inside the signed bytes: a release channel's metadata is not covered by the signature,
 * so a range read from there would be advice rather than evidence.
 */
class PackageCompatibilityTest {

    private static final String ENTRY = "lightningpom-agent-0.2.1/releases/0.2.1/COMPATIBILITY";

    @Test
    void theDeclarationInsideTheArchiveIsRead() throws IOException {
        byte[] archive = tarGz(
                "lightningpom-agent-0.2.1/releases/0.2.1/VERSION",
                "version 0.2.1\n",
                ENTRY,
                "protocol.min=1.0\nprotocol.max=1.99\nacceptsFrom=0.2.0\n");

        PackageCompatibility compatibility = PackageCompatibility.read(archive).orElseThrow();

        assertEquals(new ProtocolVersion(1, 0), compatibility.min());
        assertEquals(new ProtocolVersion(1, 99), compatibility.max());
        assertEquals("0.2.0", compatibility.acceptsFrom());
    }

    @Test
    void aPackageWithoutADeclarationIsUndeclaredRatherThanIncompatible() throws IOException {
        byte[] archive = tarGz("lightningpom-agent-0.2.1/releases/0.2.1/VERSION", "version 0.2.1\n");

        assertTrue(
                PackageCompatibility.read(archive).isEmpty(),
                "every release cut before the declaration existed must stay installable");
    }

    @Test
    void bytesThatAreNotAnArchiveAreUndeclaredAndDoNotThrow() {
        Optional<PackageCompatibility> read =
                PackageCompatibility.read("not a package".getBytes(StandardCharsets.UTF_8));

        assertTrue(read.isEmpty(), "an unreadable archive answers 'nothing declared', not an exception");
    }

    @Test
    void theRangeIsInclusiveOnBothEnds() {
        PackageCompatibility compatibility =
                new PackageCompatibility(new ProtocolVersion(1, 0), new ProtocolVersion(1, 99), null);

        assertTrue(compatibility.supports(new ProtocolVersion(1, 0)));
        assertTrue(compatibility.supports(new ProtocolVersion(1, 7)));
        assertFalse(
                compatibility.supports(new ProtocolVersion(2, 0)),
                "a major this package was never built against is outside the range");
        assertFalse(compatibility.supports(new ProtocolVersion(0, 9)));
    }

    @Test
    void aDeclarationWithoutBothEndsIsNoDeclaration() {
        assertTrue(PackageCompatibility.parse("protocol.min=1.0\n").isEmpty());
        assertTrue(PackageCompatibility.parse("protocol.min=one\nprotocol.max=two\n")
                .isEmpty());
        assertTrue(PackageCompatibility.parse("").isEmpty());
    }

    @Test
    void aRangeThatEndsBeforeItStartsIsRefused() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new PackageCompatibility(new ProtocolVersion(2, 0), new ProtocolVersion(1, 0), null));
    }

    @Test
    void anAbsentAcceptsFromIsNoFloor() {
        PackageCompatibility compatibility = PackageCompatibility.parse("protocol.min=1.0\nprotocol.max=1.99\n")
                .orElseThrow();

        assertNull(compatibility.acceptsFrom());
    }

    /** A minimal ustar archive: the reader walks headers, so a checksum and real mode bits are not needed. */
    private static byte[] tarGz(String... namesAndBodies) throws IOException {
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        for (int i = 0; i < namesAndBodies.length; i += 2) {
            byte[] body = namesAndBodies[i + 1].getBytes(StandardCharsets.UTF_8);
            byte[] header = new byte[512];
            byte[] name = namesAndBodies[i].getBytes(StandardCharsets.UTF_8);
            assertTrue(name.length < 100, "the fixture keeps every entry name inside the plain header field");
            System.arraycopy(name, 0, header, 0, name.length);
            byte[] size = String.format("%011o", body.length).getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(size, 0, header, 124, size.length);
            header[156] = '0';
            tar.write(header);
            tar.write(body);
            tar.write(new byte[(512 - body.length % 512) % 512]);
        }
        tar.write(new byte[1024]);
        ByteArrayOutputStream gzip = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(gzip)) {
            out.write(tar.toByteArray());
        }
        return gzip.toByteArray();
    }
}
