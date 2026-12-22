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
            "lightningpom.security.bootstrap-admin-password=metrics-secret-long-1"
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
