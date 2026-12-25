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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.ai.AiKnowledgeApplication;
import com.lightningpom.ai.core.kb.KbEmbedder;
import com.lightningpom.ai.core.kb.KbHashingEmbedder;
import com.lightningpom.contract.ConsoleClient;
import com.lightningpom.gateway.AccessGatewayApplication;
import com.lightningpom.identity.IdentityAccessApplication;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * The tenant knowledge-base dataset API on the real multi-service cluster: identity owns the account and the
 * session, the gateway routes, and aigc serves the datasets.
 *
 * <p>This is the suite that used to boot one context and call every route in it. On the cluster the same calls
 * cross two process boundaries - the login lands in identity, the dataset reads are forwarded to aigc -
 * so a routing table entry, a session repository read or an internal client address that is wrong shows up here
 * rather than being hidden by a shared JVM.
 *
 * <p>Ingestion needs an embedder. Production wires an OpenAI-compatible adapter; a contract suite must not
 * depend on an external model or key, so the aigc context is started with a {@link Primary}
 * {@link KbHashingEmbedder} - deterministic, keyless, and the same 256 dimensions {@code kb_chunk} stores.
 */
@Tag("standalone-delivery")
class KbDatasetClusterIT {

    private static final String LOGIN = "cluster-owner";
    private static final String PASSWORD = "cluster-secret-1";

    @TestConfiguration
    static class OfflineEmbedding {

        @Bean
        @Primary
        KbEmbedder hashingKbEmbedder() {
            return new KbHashingEmbedder();
        }
    }

    @Test
    void aDatasetIsCreatedListedUpdatedAndArchived() throws Exception {
        ConsoleClient client = signIn();

        HttpResponse<String> created = client.post(
                "/api/v1/kb/datasets",
                "{\"name\":\"Runbooks\",\"description\":\"operational runbooks\",\"topK\":3,\"scoreThreshold\":0.2}");
        assertEquals(201, created.statusCode(), created.body());
        assertTrue(created.body().contains("\"status\":\"ACTIVE\""), created.body());
        String id = ConsoleClient.field(created.body(), "id");

        HttpResponse<String> listed = client.get("/api/v1/kb/datasets");
        assertEquals(200, listed.statusCode(), listed.body());
        assertTrue(listed.body().contains("Runbooks"), listed.body());

        HttpResponse<String> updated = client.write(
                "PUT",
                "/api/v1/kb/datasets/" + id,
                "{\"name\":\"Runbooks v2\",\"description\":\"updated runbooks\",\"topK\":5,\"scoreThreshold\":0.4}");
        assertEquals(200, updated.statusCode(), updated.body());
        assertEquals("Runbooks v2", ConsoleClient.field(updated.body(), "name"));
        assertTrue(updated.body().contains("\"topK\":5"), updated.body());

        HttpResponse<String> archived = client.write("DELETE", "/api/v1/kb/datasets/" + id, null);
        assertEquals(204, archived.statusCode(), archived.body());

        HttpResponse<String> active = client.get("/api/v1/kb/datasets");
        assertFalse(active.body().contains("Runbooks v2"), active.body());
        HttpResponse<String> archivedList = client.get("/api/v1/kb/datasets?status=ARCHIVED");
        assertEquals(200, archivedList.statusCode(), archivedList.body());
        assertTrue(archivedList.body().contains("Runbooks v2"), archivedList.body());

        // Archiving twice and editing an archived row are both refused rather than silently ignored.
        HttpResponse<String> twice = client.write("DELETE", "/api/v1/kb/datasets/" + id, null);
        assertEquals(400, twice.statusCode(), twice.body());
        assertTrue(twice.body().contains("archived"), twice.body());

        HttpResponse<String> editArchived = client.write(
                "PUT",
                "/api/v1/kb/datasets/" + id,
                "{\"name\":\"Runbooks v3\",\"description\":\"archived\",\"topK\":5,\"scoreThreshold\":0.4}");
        assertEquals(400, editArchived.statusCode(), editArchived.body());
        assertTrue(editArchived.body().contains("archived"), editArchived.body());
    }

    @Test
    void theDefaultDatasetIsLazilyCreatedAndCannotBeArchived() throws Exception {
        ConsoleClient client = signIn();

        HttpResponse<String> ingested = client.post(
                "/api/v1/kb/documents",
                "{\"title\":\"Default doc\",\"sourceType\":\"MANUAL\",\"sourceRef\":\"default\","
                        + "\"content\":\"The default dataset owns this note.\"}");
        assertEquals(201, ingested.statusCode(), ingested.body());
        String datasetId = ConsoleClient.field(ingested.body(), "datasetId");
        assertEquals("00000000-0000-0000-0000-000000000001", datasetId);

        HttpResponse<String> datasets = client.get("/api/v1/kb/datasets");
        assertTrue(datasets.body().contains("\"id\":\"" + datasetId + "\""), datasets.body());

        HttpResponse<String> refused = client.write("DELETE", "/api/v1/kb/datasets/" + datasetId, null);
        assertEquals(400, refused.statusCode(), refused.body());
        assertTrue(refused.body().contains("the default dataset cannot be archived"), refused.body());
    }

    @Test
    void anArchivedDatasetRefusesIngestionAndRetrieval() throws Exception {
        ConsoleClient client = signIn();
        String datasetId = createDataset(client, "Archive target");
        ingest(client, datasetId, "Archive target doc", "Restart the gateway when alerts fire.");

        assertEquals(
                204,
                client.write("DELETE", "/api/v1/kb/datasets/" + datasetId, null).statusCode());

        HttpResponse<String> ingestAgain = client.post(
                "/api/v1/kb/documents",
                "{\"datasetId\":\"" + datasetId + "\",\"title\":\"Second\",\"sourceType\":\"MANUAL\","
                        + "\"sourceRef\":\"second\",\"content\":\"This must be refused.\"}");
        assertEquals(400, ingestAgain.statusCode(), ingestAgain.body());
        assertTrue(ingestAgain.body().contains("archived"), ingestAgain.body());

        HttpResponse<String> search = client.post(
                "/api/v1/kb/search",
                "{\"query\":\"gateway\",\"mode\":\"HYBRID\",\"topK\":5,\"datasetId\":\"" + datasetId + "\"}");
        assertEquals(400, search.statusCode(), search.body());
        assertTrue(search.body().contains("archived"), search.body());
    }

    @Test
    void documentsFilterByDatasetAndChunksNeverCarryVectors() throws Exception {
        ConsoleClient client = signIn();
        String first = createDataset(client, "Filter first");
        String second = createDataset(client, "Filter second");
        String firstDoc = ingest(
                client,
                first,
                "Gateway runbook",
                "# Gateway runbook\\n\\nRestart the gateway when alerts fire.\\n\\n# Escalate\\n\\nPage the secondary on-call.");
        ingest(client, second, "Billing manual", "Invoices are issued monthly.");

        HttpResponse<String> filtered = client.get("/api/v1/kb/documents?current=1&size=10&datasetId=" + first);
        assertEquals(200, filtered.statusCode(), filtered.body());
        assertTrue(filtered.body().contains("Gateway runbook"), filtered.body());
        assertFalse(filtered.body().contains("Billing manual"), filtered.body());
        assertTrue(filtered.body().contains("\"total\":1"), filtered.body());

        HttpResponse<String> all = client.get("/api/v1/kb/documents?current=1&size=10");
        assertTrue(all.body().contains("Gateway runbook"), all.body());
        assertTrue(all.body().contains("Billing manual"), all.body());

        HttpResponse<String> chunks = client.get("/api/v1/kb/documents/" + firstDoc + "/chunks");
        assertEquals(200, chunks.statusCode(), chunks.body());
        assertTrue(chunks.body().contains("\"heading\":\"Escalate\""), chunks.body());
        assertTrue(chunks.body().contains("Page the secondary on-call"), chunks.body());
        assertFalse(chunks.body().toLowerCase().contains("vector"), chunks.body());
        assertFalse(chunks.body().toLowerCase().contains("embedding"), chunks.body());
    }

    @Test
    void aCallerWithoutTheKbSearchActionIsRefusedBeforeReading() throws Exception {
        ConsoleClient reader = restrictedReader();

        HttpResponse<String> datasets = reader.get("/api/v1/kb/datasets");
        assertEquals(403, datasets.statusCode(), datasets.body());
        assertTrue(datasets.body().contains("FORBIDDEN"), datasets.body());

        HttpResponse<String> documents = reader.get("/api/v1/kb/documents?current=1&size=10");
        assertEquals(403, documents.statusCode(), documents.body());
        assertTrue(documents.body().contains("FORBIDDEN"), documents.body());
    }

    /**
     * A member whose only role names {@code USE_AI_CHAT} and nothing else. Every built-in role carries
     * {@code USE_KB_SEARCH}, so the refusal needs a custom role: the point of the test is the missing
     * action, not a missing account.
     */
    private ConsoleClient restrictedReader() throws Exception {
        ConsoleClient admin = signIn();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        HttpResponse<String> role = admin.post(
                "/api/v1/roles",
                "{\"slug\":\"kb-reader-" + suffix + "\",\"nameKey\":\"KB reader\",\"actions\":[\"USE_AI_CHAT\"],"
                        + "\"menus\":[],\"scopes\":[]}");
        assertEquals(201, role.statusCode(), role.body());
        String roleId = ConsoleClient.field(role.body(), "id");

        String login = "kb-reader-" + suffix;
        HttpResponse<String> created = admin.post(
                "/api/v1/users",
                "{\"loginName\":\"" + login + "\",\"displayName\":\"KB reader\","
                        + "\"password\":\"member-initial-1\",\"roles\":[\"OBSERVER\"]}");
        assertEquals(201, created.statusCode(), created.body());
        String userId = ConsoleClient.field(created.body(), "id");

        HttpResponse<String> assigned =
                admin.write("PUT", "/api/v1/members/" + userId + "/roles", "{\"roles\":[\"" + roleId + "\"]}");
        assertEquals(204, assigned.statusCode(), assigned.body());

        ConsoleClient member = newConsoleClient();
        assertEquals(200, member.signIn(login, "member-initial-1").statusCode());
        // An account created by somebody else owes a rotation before any work route answers.
        HttpResponse<String> rotated = member.write(
                "POST",
                "/api/v1/session/password",
                "{\"current\":\"member-initial-1\",\"newPassword\":\"member-secret-12\"}");
        assertEquals(204, rotated.statusCode(), rotated.body());
        return member;
    }

    private static String createDataset(ConsoleClient client, String name) throws Exception {
        HttpResponse<String> response = client.post(
                "/api/v1/kb/datasets",
                "{\"name\":\"" + name + "\",\"description\":\"contract dataset\",\"topK\":5,\"scoreThreshold\":0.05}");
        assertEquals(201, response.statusCode(), response.body());
        return ConsoleClient.field(response.body(), "id");
    }

    private static String ingest(ConsoleClient client, String datasetId, String title, String content)
            throws Exception {
        HttpResponse<String> response = client.post(
                "/api/v1/kb/documents",
                "{\"datasetId\":\"" + datasetId + "\",\"title\":\"" + title + "\",\"sourceType\":\"MANUAL\","
                        + "\"sourceRef\":\"contract\",\"content\":\"" + content + "\"}");
        assertEquals(201, response.statusCode(), response.body());
        return ConsoleClient.field(response.body(), "id");
    }

    /** The suite's services are shared per class; a fresh signed-in browser per test keeps tenants apart. */
    private ConsoleClient signIn() throws Exception {
        ConsoleClient client = newConsoleClient();
        assertEquals(200, client.signIn(LOGIN, PASSWORD).statusCode());
        return client;
    }

    private static ConsoleClient newConsoleClient() {
        return new ConsoleClient(ClusterHolder.edge);
    }

    /**
     * The cluster is started once for the class and closed after it. Starting it per test would cost more than
     * the suite's assertions are worth; each test still works in its own tenant-created rows and its own browser
     * session, so no assertion depends on another's order.
     */
    static final class ClusterHolder {

        static final String edge;

        static {
            ServiceCluster cluster = null;
            try {
                cluster = ServiceCluster.empty();
                cluster.start(
                        "identity-access",
                        IdentityAccessApplication.class,
                        "--lightningpom.security.bootstrap-admin-login=" + LOGIN,
                        "--lightningpom.security.bootstrap-admin-password=" + PASSWORD);
                cluster.start("aigc", AiKnowledgeApplication.class, new Class<?>[] {OfflineEmbedding.class});
                cluster.start("access-gateway", AccessGatewayApplication.class);
            } catch (Exception failure) {
                throw new IllegalStateException("the KB contract cluster did not start", failure);
            }
            edge = cluster.baseUrl("access-gateway");
            Runtime.getRuntime().addShutdownHook(new Thread(cluster::close, "kb-contract-cluster-shutdown"));
        }
    }
}
