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
import com.lightningpom.audit.AuditServiceApplication;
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
 * The audit chain across process boundaries: an operator's write answered by identity, read back by the audit
 * service, both through the edge.
 *
 * <p>Every process writes its own rows and hashes in its own local transaction; the read side aggregates them
 * from the shared schema. A single-context test would share one JVM's clock and one transaction boundary, so it
 * could not show that the two halves agree on a row neither of them wrote for the other.
 */
@Tag("standalone-delivery")
class CrossServiceAuditChainIT {

    private static final String ADMIN = "it_admin";
    private static final String ADMIN_SECRET = "it-admin-secret-12345";

    @Test
    void aWriteAnsweredByIdentityIsReadableByTheAuditServiceThroughTheSameEdge() throws Exception {
        try (ServiceCluster cluster = ServiceCluster.empty()) {
            cluster.start(
                    "identity-access",
                    IdentityAccessApplication.class,
                    "--lightningpom.security.bootstrap-admin-login=" + ADMIN,
                    "--lightningpom.security.bootstrap-admin-password=" + ADMIN_SECRET);
            cluster.start("audit-service", AuditServiceApplication.class);
            cluster.start("access-gateway", AccessGatewayApplication.class);

            String edge = cluster.baseUrl("access-gateway");
            HttpClient browser = HttpClient.newBuilder()
                    .cookieHandler(new CookieManager())
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();

            signIn(browser, edge);
            String plant = "edge-plant-" + System.nanoTime();
            HttpResponse<String> created =
                    postWithCsrf(browser, edge, "/api/v1/tenants", "{\"displayName\":\"" + plant + "\"}");
            assertEquals(200, created.statusCode(), "the tenant creation through the edge failed: " + created.body());

            // The write landed in the shared rows and is usable through the edge: the new tenant can be
            // selected into the session, which identity answers from its own tenant table.
            String tenantId = JsonPath.read(created.body(), "$.tenant");
            HttpResponse<String> switched =
                    postWithCsrf(browser, edge, "/api/v1/tenants/select", "{\"tenant\":\"" + tenantId + "\"}");
            assertEquals(
                    200, switched.statusCode(), "selecting the new tenant through the edge failed: " + switched.body());

            // And the audit trail the audit service assembles from those same rows carries the tenant-creation
            // event, which the edge process appended - a different writer and reader, with no shared JVM.
            HttpResponse<String> trail = send(browser, edge + "/api/v1/audit/trail", "GET", null, null);
            assertEquals(200, trail.statusCode(), "the trail read through the edge failed: " + trail.body());
            assertThat(trail.body()).contains("identity.tenant.create");
        }
    }

    private static void signIn(HttpClient browser, String edge) throws Exception {
        Csrf csrf = csrf(browser, edge);
        postWithCsrf(
                browser,
                csrf.header(),
                csrf.token(),
                edge + "/api/v1/login",
                "{\"loginName\":\"" + ADMIN + "\",\"password\":\"" + ADMIN_SECRET + "\"}");
    }

    /** Reads the session's CSRF token through the same edge the writes go through. */
    private static Csrf csrf(HttpClient browser, String edge) throws Exception {
        HttpResponse<String> answer = send(browser, edge + "/api/v1/csrf", "GET", null, null);
        assertEquals(200, answer.statusCode(), answer.body());
        return new Csrf(JsonPath.read(answer.body(), "$.headerName"), JsonPath.read(answer.body(), "$.token"));
    }

    /** A JSON POST carrying the session's CSRF token; every state-changing route asks for it. */
    private static HttpResponse<String> postWithCsrf(HttpClient browser, String edge, String path, String body)
            throws Exception {
        Csrf csrf = csrf(browser, edge);
        return postWithCsrf(browser, csrf.header(), csrf.token(), edge + path, body);
    }

    private static HttpResponse<String> postWithCsrf(
            HttpClient browser, String header, String token, String url, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header(header, token)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> answered = browser.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, answered.statusCode(), answered.body());
        return answered;
    }

    private record Csrf(String header, String token) {}

    private static HttpResponse<String> send(
            HttpClient client, String url, String method, String contentType, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10));
        if (contentType != null) {
            request.header("Content-Type", contentType);
        }
        if (body == null) {
            request.GET();
        } else {
            request.POST(HttpRequest.BodyPublishers.ofString(body));
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
