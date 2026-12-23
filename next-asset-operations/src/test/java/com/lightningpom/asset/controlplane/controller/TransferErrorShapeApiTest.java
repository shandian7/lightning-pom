package com.lightningpom.asset.controlplane.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lightningpom.core.security.Role;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The transfer door's own argument refusal, split out of the monolith-era ops suite that used to carry it.
 *
 * <p>{@code /api/v1/agents/{agentId}/transfers} belongs to this service, so the malformed-id case is asserted
 * here rather than from a module that no longer serves the route.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@Import(AssetBoundaryAuth.TestAuth.class)
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=sre_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret",
            "lightningpom.asset.credential-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
class TransferErrorShapeApiTest {

    private static final String DATABASE = "target/transfer-error-shape-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    @Test
    void anIdThatIsNotAUuidIsRefusedSayingWhatWasExpected() throws Exception {
        MockHttpSession admin = AssetBoundaryAuth.session(Role.OWNER);
        mvc.perform(get("/api/v1/agents/not-a-uuid/transfers").session(admin))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("an agent id has to be a UUID"));
    }
}
