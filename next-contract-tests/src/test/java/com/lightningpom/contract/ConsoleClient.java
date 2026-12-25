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
package com.lightningpom.contract;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * The console side of an HTTP contract test: sign in, take a CSRF token per write and send the request.
 *
 * <p>The browser contract is a session cookie plus a token in a named header, and the UI takes a fresh
 * token for every write. This helper does the same, so a test that forgets the handshake fails the way a
 * browser would.
 */
public final class ConsoleClient {

    private final HttpClient http;
    private final String baseUrl;

    public ConsoleClient(int port) {
        this("http://127.0.0.1:" + port);
    }

    /** A client aimed at an already-running cluster member, whose address is a deployment fact. */
    public ConsoleClient(String baseUrl) {
        this.baseUrl = baseUrl;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .cookieHandler(new CookieManager())
                .build();
    }

    /** The underlying client, so a caller can send a shape this helper does not name with the same cookies. */
    public HttpClient httpClient() {
        return http;
    }

    public HttpResponse<String> get(String path) throws Exception {
        return send("GET", path, null, null);
    }

    public HttpResponse<String> write(String method, String path, String body) throws Exception {
        CsrfKey key = csrf();
        return send(method, path, body, key);
    }

    public HttpResponse<String> post(String path, String body) throws Exception {
        return write("POST", path, body);
    }

    /** A write without the CSRF handshake: the browser shape a missing token produces. */
    public HttpResponse<String> postWithoutCsrf(String path, String body) throws Exception {
        return send("POST", path, body, null);
    }

    public HttpResponse<String> signIn(String loginName, String password) throws Exception {
        CsrfKey key = csrf();
        String body = "{\"loginName\":\"" + loginName + "\",\"password\":\"" + password + "\"}";
        return send("POST", "/api/v1/login", body, key);
    }

    private CsrfKey csrf() throws Exception {
        HttpResponse<String> response = get("/api/v1/csrf");
        if (response.statusCode() != 200) {
            throw new AssertionError("the CSRF handshake failed: " + response.statusCode() + " " + response.body());
        }
        return new CsrfKey(field(response.body(), "token"), field(response.body(), "headerName"));
    }

    private HttpResponse<String> send(String method, String path, String body, CsrfKey key) throws Exception {
        HttpRequest.Builder request =
                HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofSeconds(30));
        if (body == null) {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", "application/json");
            request.method(method, HttpRequest.BodyPublishers.ofString(body));
        }
        if (key != null) {
            request.header(key.headerName(), key.token());
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** The value of one string field in a flat JSON object. */
    public static String field(String json, String name) {
        String marker = "\"" + name + "\":\"";
        int start = json.indexOf(marker);
        if (start < 0) {
            throw new AssertionError("the response did not carry the field " + name + ": " + json);
        }
        int from = start + marker.length();
        int end = json.indexOf('"', from);
        return json.substring(from, end);
    }

    private record CsrfKey(String token, String headerName) {
        CsrfKey {
            if (token == null || headerName == null) {
                throw new AssertionError("the CSRF endpoint did not name a token and a header");
            }
        }
    }
}
