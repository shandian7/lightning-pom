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
import com.lightningpom.asset.AssetOperationsApplication;
import com.lightningpom.contract.ConsoleClient;
import com.lightningpom.gateway.AccessGatewayApplication;
import com.lightningpom.identity.IdentityAccessApplication;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The private-registry HTTP surface runs at the identity edge and stores its rows in asset-operations.
 *
 * <p>This is one of the routes that cannot be exercised against a single service context after the split:
 * identity answers the request but the credential is sealed by asset, so both processes and the forwarding
 * gateway have to be up for the create/list/delete chain to mean anything.
 */
@Tag("standalone-delivery")
class DockerRegistryClusterIT {

    private static final String ADMIN = "registry_admin";
    private static final String ADMIN_SECRET = "registry-admin-secret-12345";

    @Test
    void aRegistryIsCreatedListedAndDeletedAndItsSecretIsNeverAnswered() throws Exception {
        try (ServiceCluster cluster = ServiceCluster.empty()) {
            cluster.reserve("identity-access", "asset-operations", "access-gateway");
            cluster.start(
                    "identity-access",
                    IdentityAccessApplication.class,
                    "--lightningpom.security.bootstrap-admin-login=" + ADMIN,
                    "--lightningpom.security.bootstrap-admin-password=" + ADMIN_SECRET);
            cluster.start("asset-operations", AssetOperationsApplication.class);
            cluster.start("access-gateway", AccessGatewayApplication.class);

            ConsoleClient console = new ConsoleClient(cluster.baseUrl("access-gateway"));
            assertEquals(200, console.signIn(ADMIN, ADMIN_SECRET).statusCode());

            String body = "{\"host\":\"Registry.Example.com\",\"username\":\"ops\",\"secret\":\"hunter2\"}";
            var created = console.post("/api/v1/docker-registries", body);
            assertEquals(201, created.statusCode(), "create failed: " + created.body());
            assertThat(JsonPath.read(created.body(), "$.host").toString()).isEqualTo("registry.example.com");
            assertThat(JsonPath.read(created.body(), "$.username").toString()).isEqualTo("ops");
            assertThat(created.body()).doesNotContain("hunter2");

            var listed = console.get("/api/v1/docker-registries");
            assertEquals(200, listed.statusCode(), "list failed: " + listed.body());
            assertEquals("registry.example.com", JsonPath.read(listed.body(), "$.records[0].host"));
            assertThat(listed.body()).doesNotContain("hunter2");

            var duplicate = console.post("/api/v1/docker-registries", body);
            assertEquals(409, duplicate.statusCode(), "duplicate create failed: " + duplicate.body());
            assertEquals("NAME_TAKEN", JsonPath.read(duplicate.body(), "$.code"));

            String id = JsonPath.read(listed.body(), "$.records[0].id");
            var deleted = console.write("DELETE", "/api/v1/docker-registries/" + id, null);
            assertEquals(204, deleted.statusCode(), "delete failed: " + deleted.body());

            var after = console.get("/api/v1/docker-registries");
            assertEquals(200, after.statusCode());
            assertEquals(Integer.valueOf(0), JsonPath.read(after.body(), "$.records.length()"));
        }
    }
}
