package com.lightningpom.controlplane.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Tenant variables over HTTP (M15-5): OWNER writes, the list never carries a value, and a bad name is a 400
 * rather than a constraint violation surfacing as a 500.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=variable_admin",
            "lightningpom.security.bootstrap-admin-password=variable-secret-long"
        })
class TenantVariableApiTest {

    private static final String DATABASE = "target/tenant-variable-api-test-" + UUID.randomUUID() + ".db";
    private static final String ADMIN = "variable_admin";
    private static final String ADMIN_SECRET = "variable-secret-long";
    private static final String OPERATOR = "variable_operator";
    private static final String OPERATOR_SECRET = "operator-secret-long";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private UserStore users;

    @Autowired
    private PasswordHasher hasher;

    @Test
    void anOwnerWritesAndTheListShowsNamesWithoutValues() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(put("/api/v1/tenant-variables/DB_HOST")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":\"db.internal\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.key").value("DB_HOST"))
                .andExpect(jsonPath("$.secret").value(false));

        mvc.perform(put("/api/v1/tenant-variables/API_TOKEN")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":\"plain-token\",\"secret\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.secret").value(true));

        MvcResult list = mvc.perform(get("/api/v1/tenant-variables").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].key").value("API_TOKEN"))
                .andExpect(jsonPath("$.records[1].key").value("DB_HOST"))
                .andReturn();
        assertThat(list.getResponse().getContentAsString())
                .doesNotContain("plain-token")
                .doesNotContain("db.internal")
                .as("the list is a name inventory, not a copy of the configuration");
    }

    @Test
    void anOperatorCannotWriteOrReadTheSet() throws Exception {
        MockHttpSession operator = signInOperator();

        mvc.perform(put("/api/v1/tenant-variables/DB_HOST")
                        .session(operator)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":\"x\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/tenant-variables").session(operator)).andExpect(status().isForbidden());
    }

    @Test
    void aNameOutsideThePlaceholderRuleIsABadRequest() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(put("/api/v1/tenant-variables/not-a-name")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":\"x\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void deletingSaysWhetherThisCallRemovedTheRow() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        mvc.perform(put("/api/v1/tenant-variables/GONE")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":\"x\"}"))
                .andExpect(status().isOk());

        mvc.perform(delete("/api/v1/tenant-variables/GONE").session(owner).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.removed").value(true));
        mvc.perform(delete("/api/v1/tenant-variables/GONE").session(owner).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.removed").value(false));
    }

    private MockHttpSession signInOperator() throws Exception {
        if (users.findByLogin(OPERATOR).isEmpty()) {
            users.save(
                    UserAccount.local(
                            UUID.randomUUID(),
                            OPERATOR,
                            OPERATOR,
                            hasher.hash(OPERATOR_SECRET.toCharArray()),
                            Instant.now()),
                    TenantId.STANDALONE,
                    Set.of(Role.OPERATOR),
                    Instant.now());
        }
        return signIn(OPERATOR, OPERATOR_SECRET);
    }

    private MockHttpSession signIn(String loginName, String password) throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(MockMvcRequestBuilders.post("/api/v1/login")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + loginName + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk());
        return session;
    }
}
