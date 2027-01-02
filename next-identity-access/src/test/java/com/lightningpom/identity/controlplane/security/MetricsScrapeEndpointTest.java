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
package com.lightningpom.identity.controlplane.security;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The scrape token through the real security chain: a bearer header reaches the Prometheus exposition without a
 * session, and the same route still refuses no token or a wrong one. The filter's own unit test proves the
 * identity it attaches; this test proves the chain agrees with it.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.metrics.token=scrape-secret",
            "lightningpom.security.bootstrap-admin-login=metrics_admin",
            "lightningpom.security.bootstrap-admin-password=metrics-secret-long-1",
            // A cluster delivery may import a Nacos document that narrows the exposure; this test is about the
            // scrape door itself, so it pins the endpoint it exercises instead of inheriting whatever the
            // environment last wrote.
            "management.endpoints.web.exposure.include=health,metrics,prometheus"
        })
class MetricsScrapeEndpointTest {

    private static final String DATABASE = "target/metrics-scrape-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    @Test
    void aConfiguredBearerTokenReadsTheExpositionWithoutASession() throws Exception {
        mvc.perform(get("/actuator/prometheus").header("Authorization", "Bearer scrape-secret"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("jvm_memory_used_bytes")));
    }

    @Test
    void noTokenAndAWrongTokenAreRefused() throws Exception {
        mvc.perform(get("/actuator/prometheus")).andExpect(status().is4xxClientError());
        mvc.perform(get("/actuator/prometheus").header("Authorization", "Bearer wrong"))
                .andExpect(status().is4xxClientError());
    }
}
