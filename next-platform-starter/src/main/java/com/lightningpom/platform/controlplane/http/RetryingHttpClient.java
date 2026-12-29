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
package com.lightningpom.platform.controlplane.http;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Bounded retry for the idempotent reads the platform makes outbound.
 *
 * <p>A single 5xx from an identity provider is a failed sign-in, and a single 5xx from the release repository is
 * a failed upgrade; neither is the peer's intent, and neither is worth surfacing as a failure when a second
 * attempt would answer. The retry is deliberately narrow. Only GET is retried, because a GET has no side
 * effect, and only a bounded number of attempts, because a peer that is down must not turn one request into a
 * hang.
 *
 * <p>{@code Retry-After} wins over the backoff when the peer sends one: a rate-limited peer has just said how
 * long to wait, and a schedule that ignores it is a schedule that makes the peer slower. The backoff carries
 * jitter, because a fleet of control planes retrying the same peer in lockstep is the shape that turns one slow
 * answer into a small outage.
 *
 * <p>The body is read with a ceiling while it arrives rather than after it has been buffered, so a peer that
 * never stops writing cannot exhaust the heap before the size is noticed.
 */
public final class RetryingHttpClient {

    private static final int MAX_ATTEMPTS = 3;
    private static final Duration BASE_BACKOFF = Duration.ofMillis(200);
    private static final Duration MAX_BACKOFF = Duration.ofSeconds(5);

    private final HttpClient client;
    private final int maxAttempts;
    private final Duration baseBackoff;

    public RetryingHttpClient(HttpClient client) {
        this(client, MAX_ATTEMPTS, BASE_BACKOFF);
    }

    public RetryingHttpClient(HttpClient client, int maxAttempts, Duration baseBackoff) {
        this.client = Objects.requireNonNull(client, "client");
        this.maxAttempts = maxAttempts;
        this.baseBackoff = baseBackoff;
    }

    /**
     * @param headers the headers to send; empty for none
     * @param maxBytes the most the peer may answer with before the read is refused
     * @return the body of a 2xx answer
     * @throws IOException when the peer refused, answered with something else, or kept failing
     * @throws InterruptedException when the waiting was interrupted
     */
    public byte[] get(URI uri, Duration timeout, Map<String, String> headers, int maxBytes)
            throws IOException, InterruptedException {
        HttpRequest request = requestWithHeaders(uri, timeout, headers);
        IOException last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            Attempt outcome = attemptOnce(request, maxBytes);
            if (outcome.body() != null) {
                return outcome.body();
            }
            last = outcome.failure();
            if (attempt < maxAttempts) {
                pause(attempt, outcome.peerAsked());
            }
        }
        throw last == null ? new IOException("the endpoint did not answer") : last;
    }

    private static HttpRequest requestWithHeaders(URI uri, Duration timeout, Map<String, String> headers) {
        HttpRequest.Builder builder =
                HttpRequest.newBuilder(uri).timeout(timeout).GET();
        headers.forEach(builder::header);
        return builder.build();
    }

    /** One attempt: a body on a 2xx, or the failure plus the peer's requested wait on a retryable answer. */
    private record Attempt(byte[] body, IOException failure, Duration peerAsked) {}

    private Attempt attemptOnce(HttpRequest request, int maxBytes) throws IOException, InterruptedException {
        HttpResponse<InputStream> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException failed) {
            return new Attempt(null, failed, null);
        }
        byte[] body;
        try {
            body = readCapped(response.body(), maxBytes);
        } catch (IOException failed) {
            return new Attempt(null, failed, null);
        }
        int status = response.statusCode();
        if (status / 100 == 2) {
            return new Attempt(body, null, null);
        }
        if (status != 429 && status / 100 != 5) {
            // A 4xx that is not a rate limit is the peer's answer to this request; repeating it would
            // repeat the same refusal, so it ends the attempt rather than starting another one.
            throw new IOException("the endpoint answered " + status);
        }
        return new Attempt(null, new IOException("the endpoint answered " + status), retryAfter(response));
    }

    private static byte[] readCapped(InputStream body, int maxBytes) throws IOException {
        try (InputStream in = body) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8_192];
            int read;
            while ((read = in.read(chunk)) > 0) {
                if (buffer.size() + read > maxBytes) {
                    throw new IOException("the endpoint answered with more than " + maxBytes + " bytes");
                }
                buffer.write(chunk, 0, read);
            }
            return buffer.toByteArray();
        }
    }

    /** What the peer asked for, when it said anything at all. */
    private static Duration retryAfter(HttpResponse<?> response) {
        Optional<String> value = response.headers().firstValue("retry-after");
        if (value.isEmpty()) {
            return null;
        }
        String text = value.get().strip();
        try {
            long seconds = Long.parseLong(text);
            return Duration.ofSeconds(Math.max(0, Math.min(seconds, MAX_BACKOFF.toSeconds())));
        } catch (NumberFormatException notSeconds) {
            try {
                Instant when = ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant();
                Duration wait = Duration.between(Instant.now(), when);
                if (wait.isNegative()) {
                    return Duration.ZERO;
                }
                return wait.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : wait;
            } catch (DateTimeParseException notADate) {
                return null;
            }
        }
    }

    private void pause(int attempt, Duration peerAsked) throws InterruptedException {
        Duration wait = peerAsked != null ? peerAsked : backoff(attempt);
        if (wait.isZero()) {
            return;
        }
        Thread.sleep(wait.toMillis());
    }

    private Duration backoff(int attempt) {
        long ceiling = Math.min(MAX_BACKOFF.toMillis(), baseBackoff.toMillis() * (1L << (attempt - 1)));
        return Duration.ofMillis(ThreadLocalRandom.current().nextLong(1, ceiling + 1));
    }
}
