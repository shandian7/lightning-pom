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
package com.lightningpom.system.controlplane.application;

import com.lightningpom.system.core.system.SystemBackupObjectStore;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.NoSuchElementException;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * A path-style S3-compatible object store with SigV4. It deliberately does not pull a cloud SDK into the
 * distribution: the only protocol the backup needs is PUT/GET/DELETE on one bucket, and a small signer keeps the
 * credentials and the request shape reviewable.
 */
public final class S3ObjectStore implements SystemBackupObjectStore {

    private static final DateTimeFormatter AMZ_DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);
    private static final String EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofMinutes(15);
    private static final int MAX_DOWNLOAD_BYTES = 1 << 30;
    private static final int MAX_ANSWER_BYTES = 64 * 1024;

    private final URI endpoint;
    private final String bucket;
    private final String region;
    private final String accessKey;
    private final String secretKey;
    private final String prefix;
    private final HttpClient http;
    private final Clock clock;

    public S3ObjectStore(
            URI endpoint, String bucket, String region, String accessKey, String secretKey, String prefix) {
        this(
                endpoint,
                bucket,
                region,
                accessKey,
                secretKey,
                prefix,
                HttpClient.newBuilder()
                        .connectTimeout(CONNECT_TIMEOUT)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build(),
                Clock.systemUTC());
    }

    S3ObjectStore(
            URI endpoint,
            String bucket,
            String region,
            String accessKey,
            String secretKey,
            String prefix,
            HttpClient http,
            Clock clock) {
        this.endpoint = URI.create(endpoint.toString().replaceAll("/+$", ""));
        this.bucket = bucket;
        this.region = region;
        this.accessKey = accessKey;
        this.secretKey = secretKey;
        this.prefix = prefix == null ? "" : prefix.replaceAll("^/+|/+$", "");
        this.http = http;
        this.clock = clock;
    }

    @Override
    public void put(String key, byte[] bytes) {
        request("PUT", key, bytes, 200, 201, 204);
    }

    @Override
    public byte[] get(String key) {
        StoreResponse response = send("GET", key, null);
        if (response.status() == 404) {
            throw new NoSuchElementException("no object " + key);
        }
        if (response.status() / 100 != 2) {
            throw new IllegalStateException("the object store refused GET with HTTP " + response.status());
        }
        return response.body();
    }

    @Override
    public void delete(String key) {
        request("DELETE", key, null, 200, 202, 204, 404);
    }

    private void request(String method, String key, byte[] bytes, int... accepted) {
        StoreResponse response = send(method, key, bytes);
        for (int status : accepted) {
            if (response.status() == status) {
                return;
            }
        }
        throw new IllegalStateException("the object store refused " + method + " with HTTP " + response.status());
    }

    /**
     * One request against the object store, with a timeout on the request and a ceiling on what the peer may
     * answer.
     *
     * <p>The ceiling is enforced while the body arrives rather than after it has been buffered, because
     * {@code ofByteArray} would hold whatever the peer sent before anything noticed how much that was - a
     * store that never stops writing is a store that takes the heap down with it. The download ceiling is
     * generous because a backup archive is large; the answer ceiling is small because a PUT or a DELETE
     * answers with nothing at all.
     */
    private StoreResponse send(String method, String key, byte[] bytes) {
        try {
            String objectPath = objectPath(key);
            URI uri = URI.create(endpoint + "/" + bucket + objectPath);
            String amzDate = AMZ_DATE.format(clock.instant());
            String date = DATE.format(clock.instant());
            String payloadHash = bytes == null ? EMPTY_SHA256 : sha256(bytes);
            String host = uri.getAuthority();
            // SigV4 requires literal LF, never the platform line separator, so build the canonical
            // request by joining with "\n" instead of a %n-based format string.
            String canonical = String.join(
                    "\n",
                    method,
                    objectPath,
                    "",
                    "host:" + host,
                    "x-amz-content-sha256:" + payloadHash,
                    "x-amz-date:" + amzDate,
                    "",
                    "host;x-amz-content-sha256;x-amz-date",
                    payloadHash);
            String scope = date + "/" + region + "/s3/aws4_request";
            String toSign = "AWS4-HMAC-SHA256\n" + amzDate + "\n" + scope + "\n"
                    + sha256(canonical.getBytes(StandardCharsets.UTF_8));
            String signature = HexFormat.of().formatHex(hmac(signingKey(date), toSign));
            String authorization = "AWS4-HMAC-SHA256 Credential=" + accessKey + "/" + scope
                    + ", SignedHeaders=host;x-amz-content-sha256;x-amz-date, Signature=" + signature;
            HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                    .timeout(REQUEST_TIMEOUT)
                    .header("x-amz-date", amzDate)
                    .header("x-amz-content-sha256", payloadHash)
                    .header("Authorization", authorization);
            if ("PUT".equals(method)) {
                request.PUT(HttpRequest.BodyPublishers.ofByteArray(bytes));
            } else if ("DELETE".equals(method)) {
                request.DELETE();
            } else {
                request.GET();
            }
            HttpResponse<InputStream> response = http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            byte[] answer = readCapped(response.body(), "GET".equals(method) ? MAX_DOWNLOAD_BYTES : MAX_ANSWER_BYTES);
            return new StoreResponse(status, answer);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("the object store request was interrupted", e);
        } catch (IOException e) {
            throw new IllegalStateException("the object store is unreachable: " + e.getMessage(), e);
        }
    }

    /** What the store answered: the status and the body, both bounded. */
    private record StoreResponse(int status, byte[] body) {}

    private static byte[] readCapped(InputStream body, int maxBytes) throws IOException {
        try (InputStream in = body) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8_192];
            int read;
            while ((read = in.read(chunk)) > 0) {
                if (buffer.size() + read > maxBytes) {
                    throw new IOException("the object store answered with more than " + maxBytes + " bytes");
                }
                buffer.write(chunk, 0, read);
            }
            return buffer.toByteArray();
        }
    }

    private String objectPath(String key) {
        String full = prefix.isEmpty() ? key : prefix + "/" + key;
        return "/"
                + Arrays.stream(full.split("/", -1)).map(S3ObjectStore::encode).collect(Collectors.joining("/"));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~");
    }

    private byte[] signingKey(String date) {
        byte[] kDate = hmac(("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8), date);
        byte[] kRegion = hmac(kDate, region);
        byte[] kService = hmac(kRegion, "s3");
        return hmac(kService, "aws4_request");
    }

    private static byte[] hmac(byte[] key, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC is not available", e);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
