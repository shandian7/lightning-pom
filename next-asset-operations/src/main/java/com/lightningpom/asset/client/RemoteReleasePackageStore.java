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
package com.lightningpom.asset.client;

import com.lightningpom.client.RemoteCall;
import com.lightningpom.core.port.ReleasePackageStore;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * The release package store, reached over HTTP in the service that owns the release channel.
 *
 * <p>The bytes an upgrade package is made of live with the service that owns the channel, so this module
 * fetches them over the wire and writes them to its own ground. The download is therefore bytes in, bytes
 * out: the owner serves the package, and the caller lands it where its own executor expects it.
 *
 * <p>The unpack is the same shape. The archive is the caller's own file, so it travels to the owner, which
 * unpacks it under the same bounds every other caller gets, and answers with the unpacked tree; the caller
 * writes that tree into place. The rule that no entry may escape its directory is enforced on both sides,
 * because the answer is a tarball and a tarball is exactly the shape a malicious archive uses.
 */
public final class RemoteReleasePackageStore implements ReleasePackageStore {

    /** The service that owns the release channel and the upgrade centre. */
    private static final String SERVICE = "system-config";

    private final RestClient http;
    private final String baseUrl;

    public RemoteReleasePackageStore(RestClient.Builder builder, String baseUrl) {
        this.baseUrl = baseUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public void download(String url, Path target) {
        byte[] bytes = RemoteCall.call(
                SERVICE, "ReleasePackageStore.download", () -> post("/internal/release-package-store/download", url));
        write(target, bytes);
    }

    @Override
    public boolean downloadIfPresent(String url, Path target) {
        try {
            byte[] bytes = post("/internal/release-package-store/download-if-present", url);
            write(target, bytes);
            return true;
        } catch (HttpClientErrorException.NotFound absent) {
            // The optional sibling is absent, not refused: a channel that never published one is not an
            // error, because the Ed25519 signature is the mandatory check.
            return false;
        } catch (RestClientException refused) {
            throw RemoteCall.refusal(SERVICE, "ReleasePackageStore.downloadIfPresent", refused);
        }
    }

    @Override
    public void unpack(Path archive, Path target) {
        byte[] unpacked = RemoteCall.call(
                SERVICE,
                "ReleasePackageStore.unpack",
                () -> http.post()
                        .uri("/internal/release-package-store/unpack")
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .body(new FileSystemResource(archive))
                        .retrieve()
                        .body(byte[].class));
        extract(unpacked, target);
    }

    private byte[] post(String path, String url) {
        return http.post()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ReleasePackageRequest(url))
                .retrieve()
                .body(byte[].class);
    }

    private static void write(Path target, byte[] bytes) {
        try {
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(target, bytes);
        } catch (IOException refused) {
            throw new IllegalStateException(
                    "the package could not be written to " + target + ": " + refused.getMessage(), refused);
        }
    }

    /** Writes the unpacked tree out, refusing an entry that normalises outside the target directory. */
    private static void extract(byte[] archive, Path target) {
        try {
            Files.createDirectories(target);
            try (InputStream in = new ByteArrayInputStream(archive);
                    GZIPInputStream gzip = new GZIPInputStream(in);
                    TarArchiveInputStream tar = new TarArchiveInputStream(gzip)) {
                TarArchiveEntry entry;
                while ((entry = tar.getNextEntry()) != null) {
                    Path resolved = target.resolve(entry.getName()).normalize();
                    if (!resolved.startsWith(target)) {
                        throw new IllegalStateException(
                                "the unpacked package has an entry outside its directory: " + entry.getName());
                    }
                    if (entry.isDirectory()) {
                        Files.createDirectories(resolved);
                        continue;
                    }
                    Path parent = resolved.getParent();
                    if (parent != null) {
                        Files.createDirectories(parent);
                    }
                    try (OutputStream out = Files.newOutputStream(resolved)) {
                        tar.transferTo(out);
                    }
                }
            }
        } catch (IOException refused) {
            throw new IllegalStateException(
                    "the unpacked package could not be written: " + refused.getMessage(), refused);
        }
    }

    @Override
    public String toString() {
        return "RemoteReleasePackageStore[" + baseUrl + "]";
    }
}
