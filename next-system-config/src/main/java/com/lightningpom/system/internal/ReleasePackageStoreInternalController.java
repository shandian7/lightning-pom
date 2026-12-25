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
package com.lightningpom.system.internal;

import com.lightningpom.core.port.ReleasePackageStore;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The release channel's byte-moving steps, as the asset-operations service uses them.
 *
 * <p>The package bytes live with the upgrade centre, so the caller asks here and writes the answer into
 * its own ground. The target path is never taken from the wire: the owner writes into a private temporary
 * directory and returns the bytes, which keeps a caller from naming a path on this service's disk. The
 * unpack is the same shape reversed - the caller sends its archive, this service unpacks it under the
 * same bounds every other caller gets, and returns the unpacked tree as a tar.gz.
 */
@RestController
@RequestMapping("/internal/release-package-store")
public class ReleasePackageStoreInternalController {

    private final ReleasePackageStore packages;

    public ReleasePackageStoreInternalController(ReleasePackageStore packages) {
        this.packages = packages;
    }

    /** Fetches the package at the channel's URL and returns its bytes. */
    @PostMapping("/download")
    public byte[] download(@RequestBody PackageRequest request) {
        return fetch(request.url(), false);
    }

    /** Fetches the optional sibling; a channel that never published it answers 404. */
    @PostMapping("/download-if-present")
    public byte[] downloadIfPresent(@RequestBody PackageRequest request) {
        byte[] bytes = fetch(request.url(), true);
        if (bytes == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no optional package at that channel");
        }
        return bytes;
    }

    /** Unpacks the caller's archive under the owner's bounds and returns the tree. */
    @PostMapping("/unpack")
    public byte[] unpack(@RequestBody byte[] archive) {
        try {
            Path work = Files.createTempDirectory("release-unpack-");
            try {
                Path packed = work.resolve("package.tar.gz");
                Files.write(packed, archive);
                Path unpacked = work.resolve("tree");
                packages.unpack(packed, unpacked);
                return tar(unpacked);
            } finally {
                deleteTree(work);
            }
        } catch (IOException refused) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "the package could not be unpacked: " + refused.getMessage());
        }
    }

    private byte[] fetch(String url, boolean optional) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("a package download needs a channel URL");
        }
        try {
            Path work = Files.createTempDirectory("release-download-");
            try {
                Path target = work.resolve("package");
                boolean present = optional ? packages.downloadIfPresent(url, target) : fetchRequired(url, target);
                return present ? Files.readAllBytes(target) : null;
            } finally {
                deleteTree(work);
            }
        } catch (IOException refused) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "the channel could not be read: " + refused.getMessage());
        }
    }

    private boolean fetchRequired(String url, Path target) {
        packages.download(url, target);
        return true;
    }

    /** Re-packs the unpacked tree; the caller writes it into its own ground with the same escape guard. */
    private static byte[] tar(Path tree) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes);
                TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            if (Files.exists(tree)) {
                try (var paths = Files.walk(tree)) {
                    for (Path path : paths.filter(p -> !p.equals(tree)).toList()) {
                        String name = tree.relativize(path).toString().replace('\\', '/');
                        TarArchiveEntry entry = new TarArchiveEntry(path.toFile(), name);
                        tar.putArchiveEntry(entry);
                        if (!Files.isDirectory(path)) {
                            try (InputStream in = Files.newInputStream(path)) {
                                in.transferTo(tar);
                            }
                        }
                        tar.closeArchiveEntry();
                    }
                }
            }
        }
        return bytes.toByteArray();
    }

    private static void deleteTree(Path root) {
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException ignored) {
            // A temporary directory that survives a failed cleanup is not worth failing the caller over.
        }
    }

    /** The body of one package fetch: only the channel address travels. */
    public record PackageRequest(String url) {}
}
