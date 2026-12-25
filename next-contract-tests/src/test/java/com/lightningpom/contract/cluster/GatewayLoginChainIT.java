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
package com.lightningpom.contract.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.gateway.AccessGatewayApplication;
import com.lightningpom.identity.IdentityAccessApplication;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The first suite on the real multi-service cluster: a browser's sign-in at the edge answered by identity.
 *
 * <p>It exists because no single-context test can prove the two halves of the split's edge claim. The request
 * goes to the gateway's port and is forwarded to identity's; the answer comes back through the same hop. And
 * the follow-up {@code GET /api/v1/session} succeeds because both processes read the same session row from the
 * shared schema - not because they share a JVM, which is what a {@code @SpringBootTest} against one application
 * would have quietly assumed.
 */
@Tag("standalone-delivery")
class GatewayLoginChainIT {

    private static final String ADMIN = "it_admin";
    private static final String ADMIN_SECRET = "it-admin-secret-12345";

    @Test
    void signInAtTheEdgeIsAnsweredByIdentityAndReadsBackThroughTheSameRoute() throws Exception {
        try (ServiceCluster cluster = ServiceCluster.empty()) {
            cluster.start(
                    "identity-access",
                    IdentityAccessApplication.class,
                    "--lightningpom.security.bootstrap-admin-login=" + ADMIN,
                    "--lightningpom.security.bootstrap-admin-password=" + ADMIN_SECRET);
            cluster.start("access-gateway", AccessGatewayApplication.class);

            String edge = cluster.baseUrl("access-gateway");
            HttpClient browser = HttpClient.newBuilder()
                    .cookieHandler(new CookieManager())
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();

            HttpResponse<String> csrf = send(browser, edge + "/api/v1/csrf", "GET", null, null, null);
            assertEquals(
                    200, csrf.statusCode(), "the gateway should forward the CSRF read to identity: " + csrf.body());
            String token = JsonPath.read(csrf.body(), "$.token");
            String header = JsonPath.read(csrf.body(), "$.headerName");

            HttpResponse<String> login = send(
                    browser,
                    edge + "/api/v1/login",
                    "POST",
                    header,
                    token,
                    "{\"loginName\":\"" + ADMIN + "\",\"password\":\"" + ADMIN_SECRET + "\"}");
            assertEquals(200, login.statusCode(), "sign-in through the edge failed: " + login.body());

            HttpResponse<String> session = send(browser, edge + "/api/v1/session", "GET", null, null, null);
            assertEquals(200, session.statusCode(), "the established session was not readable through the edge");
            assertThat(session.body()).contains(ADMIN);
        }
    }

    private static HttpResponse<String> send(
            HttpClient client, String url, String method, String headerName, String headerValue, String body)
            throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10));
        if (headerName != null) {
            request.header(headerName, headerValue);
        }
        if (body == null) {
            request.GET();
        } else {
            request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
