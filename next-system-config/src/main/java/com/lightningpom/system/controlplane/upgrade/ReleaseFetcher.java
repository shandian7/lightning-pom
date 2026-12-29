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

import com.lightningpom.core.port.ReleasePackageStore;
import com.lightningpom.core.system.ReleaseChannelException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.zip.GZIPInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;

/**
 * Downloads a release package and unpacks it - the two steps that move the most bytes (upgrade centre P2).
 *
 * <p>Both steps are bounded and both refuse a path that would escape its target. The download stops at
 * {@link #MAX_BYTES}; the unpack resolves every entry name against the destination and refuses one that
 * normalises outside it, which is the shape a malicious tarball uses to write anywhere.
 *
 * <p>Redirects are followed by hand rather than by the HttpClient, because a private release repository's
 * download URL answers one authenticated 302 before the storage host serves the bytes. The credential - the
 * same opt-in {@code lightningpom.upgrade.channel-token} the channel reads with - is re-sent only to a hop
 * that stays on the authority the download started from; a cross-host hop carries no credential, which is
 * also where the chain ends on a real private repository. The hop count is bounded, and the underlying
 * client follows no redirect on its own, so every hop in the chain is one this class chose to make.
 */
public final class ReleaseFetcher implements ReleasePackageStore {

    /** One gibibyte: the same order as a delivery, and a ceiling that stops one wrong URL filling a disk. */
    public static final long MAX_BYTES = 1024L * 1024 * 1024;

    /** The private-repository chain is one authenticated 302; three hops is generous, ten is an abuser. */
    static final int MAX_REDIRECTS = 3;

    private final HttpClient http;
    private final Duration timeout;
    private final String token;

    public ReleaseFetcher(HttpClient http, Duration timeout) {
        this(http, timeout, "");
    }

    /** The token form: a blank token is the public-repository default and sends no Authorization header. */
    public ReleaseFetcher(HttpClient http, Duration timeout, String token) {
        this.http = http;
        this.timeout = timeout;
        this.token = token;
    }

    /** Downloads to {@code target}, refusing a body longer than the ceiling. */
    @Override
    public void download(String url, Path target) {
        fetch(url, target, false);
    }

    /** The optional sibling ({@code .sha256}): absent is an answer, not a failure. */
    @Override
    public boolean downloadIfPresent(String url, Path target) {
        return fetch(url, target, true);
    }

    private boolean fetch(String url, Path target, boolean optional) {
        URI origin = URI.create(url);
        // The air-gapped channel names its packages with `file:` URIs, so "download" there is a bounded
        // copy. The same ceiling and the same absent-is-an-answer rule for an optional sibling apply.
        if ("file".equalsIgnoreCase(origin.getScheme())) {
            return copyLocal(origin, target, optional);
        }
        try {
            HttpResponse<InputStream> response = followRedirects(origin, send(origin, origin));
            return writePackage(response, target, optional);
        } catch (IOException | InterruptedException refused) {
            if (refused instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new ReleaseChannelException("the package could not be downloaded: " + refused.getMessage(), refused);
        }
    }

    /** Follows the redirect chain by hand; each hop keeps the credential only on the download's own authority. */
    private HttpResponse<InputStream> followRedirects(URI origin, HttpResponse<InputStream> response)
            throws IOException, InterruptedException {
        int hops = 0;
        while (isRedirect(response.statusCode())) {
            if (hops++ >= MAX_REDIRECTS) {
                throw new ReleaseChannelException(
                        "the package download redirected more than " + MAX_REDIRECTS + " times");
            }
            URI next = redirectTarget(response);
            drain(response);
            response = send(next, origin);
        }
        return response;
    }

    private boolean writePackage(HttpResponse<InputStream> response, Path target, boolean optional) throws IOException {
        if (response.statusCode() / 100 != 2) {
            int status = response.statusCode();
            drain(response);
            if (optional && (status == 404 || status == 410)) {
                return false;
            }
            throw new ReleaseChannelException("the package download answered " + status);
        }
        copyBody(response, target);
        return true;
    }

    /**
     * Closes a body that is not the package: a redirect's answer before hopping on, and a refusal before
     * it is thrown or reported as absent.
     */
    private static void drain(HttpResponse<InputStream> response) throws IOException {
        try (InputStream abandoned = response.body()) {
            // Closed on leaving the try block.
        }
    }

    private static void copyBody(HttpResponse<InputStream> response, Path target) throws IOException {
        long written = 0;
        try (InputStream in = response.body();
                OutputStream out = Files.newOutputStream(target)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                written += read;
                if (written > MAX_BYTES) {
                    throw new ReleaseChannelException("the package is larger than 1 GiB");
                }
                out.write(buffer, 0, read);
            }
        }
    }

    private boolean copyLocal(URI origin, Path target, boolean optional) {
        final Path source;
        try {
            source = Path.of(origin);
        } catch (FileSystemNotFoundException | IllegalArgumentException refused) {
            throw new ReleaseChannelException("the package address is not a file: " + refused.getMessage(), refused);
        }
        if (!Files.isRegularFile(source)) {
            if (optional) {
                return false;
            }
            throw new ReleaseChannelException("the package download answered 404");
        }
        try {
            if (Files.size(source) > MAX_BYTES) {
                throw new ReleaseChannelException("the package is larger than 1 GiB");
            }
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException refused) {
            throw new ReleaseChannelException("the package could not be read: " + refused.getMessage(), refused);
        }
        return true;
    }

    /** One GET with the credential attached only when this hop is still on the download's own authority. */
    private HttpResponse<InputStream> send(URI to, URI origin) throws IOException, InterruptedException {
        HttpRequest.Builder request =
                HttpRequest.newBuilder(to).timeout(timeout).GET();
        if (!token.isBlank() && sameAuthority(to, origin)) {
            request.header("Authorization", "token " + token);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    private static boolean isRedirect(int statusCode) {
        return statusCode == 301 || statusCode == 302 || statusCode == 303 || statusCode == 307 || statusCode == 308;
    }

    /** The {@code Location} of a redirect, resolved against the address that answered it. */
    private static URI redirectTarget(HttpResponse<InputStream> response) {
        String location = response.headers()
                .firstValue("Location")
                .orElseThrow(() -> new ReleaseChannelException(
                        "the package download answered " + response.statusCode() + " with no Location"));
        return response.uri().resolve(location);
    }

    private static boolean sameAuthority(URI left, URI right) {
        return left.getScheme().equals(right.getScheme())
                && left.getHost().equals(right.getHost())
                && left.getPort() == right.getPort();
    }

    /** Unpacks a {@code .tar.gz} into {@code target}, refusing an entry that escapes it. */
    @Override
    public void unpack(Path archive, Path target) {
        try {
            Files.createDirectories(target);
        } catch (IOException refused) {
            throw new ReleaseChannelException(
                    "the unpack directory could not be created: " + refused.getMessage(), refused);
        }
        try (InputStream file = Files.newInputStream(archive);
                GZIPInputStream gzip = new GZIPInputStream(file);
                TarArchiveInputStream tar = new TarArchiveInputStream(gzip)) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextEntry()) != null) {
                Path resolved = target.resolve(entry.getName()).normalize();
                if (!resolved.startsWith(target)) {
                    throw new ReleaseChannelException(
                            "the package has an entry outside its directory: " + entry.getName());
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
        } catch (IOException refused) {
            throw new ReleaseChannelException("the package could not be unpacked: " + refused.getMessage(), refused);
        }
    }
}
