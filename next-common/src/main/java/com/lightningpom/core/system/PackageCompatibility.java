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

import com.lightningpom.protocol.ProtocolVersion;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Optional;
import java.util.Properties;
import java.util.zip.GZIPInputStream;

/**
 * What a release package says about the peers it can live with.
 *
 * <p>The platform decides what to offer a machine, and the machine decides what to install. Both decisions
 * used to rest on the package's version number alone, which says nothing about the wire format: a package
 * built for protocol 2.0 carries the same kind of version string as one built for 1.0, and installing it on
 * a 1.0 platform yields an agent that starts and then cannot hold a session. The package therefore declares
 * its own range in a file it carries - {@code COMPATIBILITY} at the release root, beside {@code VERSION} -
 * so the answer travels with the bytes that were signed rather than with a channel's metadata.
 *
 * <p>The declaration is three lines:
 *
 * <pre>
 * protocol.min=1.0
 * protocol.max=1.99
 * acceptsFrom=0.2.0
 * </pre>
 *
 * <p>{@code acceptsFrom} is the oldest machine the package may be installed over, which is a different
 * question from the platform's configured floor: the floor is an operator's policy, this is the build's own
 * claim about what it can migrate from. Both are applied, and the stricter one wins.
 *
 * <p>A package that carries no declaration is treated as undeclared rather than as incompatible - every
 * release cut before this file existed would otherwise be uninstallable. The gate is an addition, not a
 * replacement: the signature, the version monotonicity and the session handshake all still stand.
 */
public record PackageCompatibility(ProtocolVersion min, ProtocolVersion max, String acceptsFrom) {

    /** The entry name the declaration travels under, at the package's release root. */
    public static final String ENTRY = "COMPATIBILITY";

    private static final int BLOCK = 512;
    private static final int NAME_LENGTH = 100;
    private static final int SIZE_OFFSET = 124;
    private static final int SIZE_LENGTH = 12;
    private static final int PREFIX_OFFSET = 345;
    private static final int PREFIX_LENGTH = 155;

    public PackageCompatibility {
        if (min == null || max == null) {
            throw new IllegalArgumentException("a compatibility declaration needs both ends of the range");
        }
        if (max.compareTo(min) < 0) {
            throw new IllegalArgumentException("the protocol range ends before it starts: " + min + ".." + max);
        }
        acceptsFrom = acceptsFrom == null || acceptsFrom.isBlank() ? null : acceptsFrom.trim();
    }

    /** Whether a peer speaking {@code peer} is inside the range this package implements. */
    public boolean supports(ProtocolVersion peer) {
        return peer != null && peer.compareTo(min) >= 0 && peer.compareTo(max) <= 0;
    }

    /**
     * The declaration carried by a {@code tar.gz} package, or empty when it carries none.
     *
     * <p>Reading is deliberately forgiving: an archive this cannot read is the same answer as an archive
     * that says nothing, because the caller's next steps (signature, version, handshake) are what actually
     * decide whether a package may be installed.
     */
    public static Optional<PackageCompatibility> read(byte[] archive) {
        if (archive == null || archive.length == 0) {
            return Optional.empty();
        }
        byte[] declaration;
        try {
            declaration = entry(archive, ENTRY);
        } catch (IOException | RuntimeException unreadable) {
            return Optional.empty();
        }
        return declaration.length == 0 ? Optional.empty() : parse(new String(declaration, StandardCharsets.UTF_8));
    }

    /** Parses the declaration text itself, separated from the archive walk so both can be tested alone. */
    static Optional<PackageCompatibility> parse(String text) {
        Properties values = new Properties();
        try {
            values.load(new StringReader(text));
        } catch (IOException impossible) {
            return Optional.empty();
        }
        ProtocolVersion min = version(values.getProperty("protocol.min"));
        ProtocolVersion max = version(values.getProperty("protocol.max"));
        if (min == null || max == null) {
            return Optional.empty();
        }
        return Optional.of(new PackageCompatibility(min, max, values.getProperty("acceptsFrom")));
    }

    private static ProtocolVersion version(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String[] parts = text.trim().split("\\.");
        if (parts.length != 2) {
            return null;
        }
        try {
            return new ProtocolVersion(Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()));
        } catch (NumberFormatException notAVersion) {
            return null;
        }
    }

    private static byte[] entry(byte[] archive, String wanted) throws IOException {
        ByteArrayOutputStream expanded = new ByteArrayOutputStream();
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(archive))) {
            gzip.transferTo(expanded);
        }
        byte[] tar = expanded.toByteArray();
        for (int offset = 0; offset + BLOCK <= tar.length; ) {
            if (isZero(tar, offset, BLOCK)) {
                return new byte[0];
            }
            String name = text(tar, offset, NAME_LENGTH);
            String prefix = text(tar, offset + PREFIX_OFFSET, PREFIX_LENGTH);
            long size = size(tar, offset);
            if (size < 0 || size > tar.length) {
                return new byte[0];
            }
            int dataAt = offset + BLOCK;
            String full = prefix.isEmpty() ? name : prefix + "/" + name;
            if (full.equals(wanted) || full.endsWith("/" + wanted)) {
                if (size > tar.length - dataAt) {
                    return new byte[0];
                }
                return Arrays.copyOfRange(tar, dataAt, dataAt + (int) size);
            }
            long padded = (size + BLOCK - 1) / BLOCK * BLOCK;
            offset = (int) (dataAt + padded);
        }
        return new byte[0];
    }

    private static String text(byte[] block, int offset, int length) {
        int end = offset;
        while (end < offset + length && block[end] != 0) {
            end++;
        }
        return new String(block, offset, end - offset, StandardCharsets.UTF_8).trim();
    }

    private static long size(byte[] block, int offset) {
        String digits = text(block, offset + SIZE_OFFSET, SIZE_LENGTH);
        if (digits.isEmpty()) {
            return 0;
        }
        try {
            return Long.parseLong(digits, 8);
        } catch (NumberFormatException notOctal) {
            // A base-256 size (GNU) or a record this cannot read: treat the archive as undeclared.
            return -1;
        }
    }

    private static boolean isZero(byte[] block, int offset, int length) {
        for (int i = offset; i < offset + length; i++) {
            if (block[i] != 0) {
                return false;
            }
        }
        return true;
    }
}
