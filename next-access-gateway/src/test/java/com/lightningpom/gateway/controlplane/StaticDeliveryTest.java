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
package com.lightningpom.gateway.controlplane;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * What a browser is told about the files the console is made of, asked over a real connector.
 *
 * <p>MockMvc never reaches the servlet container, so it cannot see either of the two decisions this class holds:
 * the {@code Cache-Control} headers the resource handlers write, and the compression the connector applies. Both
 * are transfer behaviour rather than business behaviour, which is exactly why they are hard to notice when they
 * regress - a console that works but re-downloads a megabyte on every load, or one that serves a stale bundle for
 * a year, looks correct in every functional test.
 *
 * <p>The headers are asserted as separate facts, not as one equality with the header's rendering: the year-long
 * {@code max-age}, the {@code public} (a shared cache may store it), and {@code immutable} (do not revalidate
 * even on a reload) are what make the cache safe beside the hash in the file name. The shell is the exception and
 * gets its own assertion: it names those hashed files, so a browser must revalidate it before reusing it.
 */
@Tag("standalone-delivery")
@Import(GatewayBoundaryAuth.TestAuth.class)
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "lightningpom.security.bootstrap-admin-login=static_delivery_admin",
            "lightningpom.security.bootstrap-admin-password=static-delivery-secret"
        })
class StaticDeliveryTest {

    private static final String DATABASE = "target/static-delivery-" + UUID.randomUUID() + ".db";

    /** The shell's mount point; a page carrying it is the fallback answer, never an asset. */
    private static final String SHELL_MARKER = "id=\"lightningpom-shell\"";

    /** The entry script the build injected into the shell: a hashed file, therefore immutable. */
    private static final Pattern HAS_SCRIPT = Pattern.compile("src=\"(/assets/[^\"]+\\.js)\"");

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @LocalServerPort
    private int port;

    @Test
    void aHashedAssetIsImmutableWhileTheShellIsRevalidated() throws Exception {
        String entry = entryScript();

        HttpResponse<byte[]> asset = get(entry, null);
        assertEquals(200, asset.statusCode(), "the entry script named by the shell did not come back");
        String assetCache = header(asset, "cache-control");
        assertNotNull(assetCache, "a hashed asset answered without a Cache-Control header");
        assertTrue(assetCache.contains("max-age=31536000"), "a hashed asset is not cached for a year: " + assetCache);
        assertTrue(assetCache.contains("public"), "a hashed asset is not cacheable by a shared cache: " + assetCache);
        assertTrue(assetCache.contains("immutable"), "a hashed asset is revalidated: " + assetCache);

        HttpResponse<byte[]> shell = get("/index.html", null);
        assertEquals(200, shell.statusCode());
        String shellCache = String.valueOf(header(shell, "cache-control"));
        assertFalse(
                shellCache.contains("immutable"),
                "the shell was pinned as immutable, so an upgrade would never arrive");
        assertFalse(
                shellCache.contains("max-age=31536000"),
                "the shell got a year-long cache although the asset names inside it move: " + shellCache);
        assertTrue(shellCache.contains("no-cache"), "the shell is not revalidated before reuse: " + shellCache);
    }

    /**
     * An API answer is not a build artifact. An unauthenticated call is the cheapest real API answer there is -
     * the gateway's own 401 contract document - and it is exactly the class of response a shared cache must not
     * store; the route itself is incidental to the caching claim.
     */
    @Test
    void theApiIsNotCachedAsIfItWereABuildArtifact() throws Exception {
        HttpResponse<byte[]> answer = get("/api/v1/session", null);

        assertEquals(401, answer.statusCode());
        String cache = String.valueOf(header(answer, "cache-control"));
        assertFalse(cache.contains("immutable"), "an API answer was marked immutable");
        assertFalse(cache.contains("max-age=31536000"), "an API answer was cached for a year: " + cache);
        assertTrue(body(answer).contains("\"code\""), "the API answer stopped being the contract's JSON");
    }

    /**
     * A missed chunk is the ordinary failure after a deploy: the browser that holds an old page asks for a file
     * the new build does not have. Answering that request with the shell would hand the browser HTML where it
     * expects JavaScript, and the browser would report a MIME-type error instead of a missing file; a 404 is the
     * answer that names the real situation.
     */
    @Test
    void aMissingAssetIsNotFoundRatherThanAnsweredWithTheShell() throws Exception {
        HttpResponse<byte[]> missing = get("/assets/no-such-chunk-" + UUID.randomUUID() + ".js", null);

        assertEquals(404, missing.statusCode());
        assertFalse(body(missing).contains(SHELL_MARKER), "the shell answered for a file the build does not ship");
        assertFalse(
                String.valueOf(header(missing, "content-type")).contains("text/html"),
                "a missing asset came back as a page");
    }

    /**
     * The console's entry script is the largest transfer a cold load makes. {@code Accept-Encoding: gzip} is what
     * every browser sends; the answer carrying {@code Content-Encoding: gzip} is the property
     * {@code server.compression.enabled} exists for. The assertion is on the header rather than on a byte count
     * because the point is the decision, not this build's exact size.
     */
    @Test
    void theEntryScriptIsCompressedForABrowserThatAsks() throws Exception {
        HttpResponse<byte[]> compressed = get(entryScript(), "gzip");

        assertEquals(200, compressed.statusCode());
        assertEquals(
                "gzip",
                header(compressed, "content-encoding"),
                "the entry script was not compressed for a browser that advertised gzip");
    }

    /** What the shell points the browser at: read from the served page, so a rebuild needs no test edit. */
    private String entryScript() throws IOException, InterruptedException {
        HttpResponse<byte[]> shell = get("/index.html", null);
        assertEquals(200, shell.statusCode());
        Matcher matcher = HAS_SCRIPT.matcher(body(shell));
        assertTrue(
                matcher.find(),
                "the delivered shell names no entry script; drop a frontend build into the slot before the gate");
        return matcher.group(1);
    }

    private HttpResponse<byte[]> get(String path, String acceptEncoding) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .GET();
        if (acceptEncoding != null) {
            request.header("Accept-Encoding", acceptEncoding);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static String header(HttpResponse<?> response, String name) {
        List<String> values = response.headers().allValues(name);
        return values.isEmpty() ? null : values.getFirst();
    }

    private static String body(HttpResponse<byte[]> response) {
        return new String(response.body(), StandardCharsets.UTF_8);
    }
}
