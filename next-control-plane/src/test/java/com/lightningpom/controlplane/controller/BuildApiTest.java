package com.lightningpom.controlplane.controller;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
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

/**
 * The three repository routes end to end. Standalone-delivery for the same reason the other full-context
 * controller tests are: the cluster profile boots against Nacos, which a unit test does not reach. The credential never comes back: the create answer and the list
 * answer both carry the row's handle, and a second row for the same url is the conflict the operator can act
 * on. The secret half is the cipher test's job; the row half is the store test's.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=build_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret"
        })
class BuildApiTest {

    private static final String DATABASE = "target/build-api-test-" + UUID.randomUUID() + ".db";
    private static final String ADMIN = "build_admin";
    private static final String ADMIN_SECRET = "first-operator-secret";
    private static final String OPERATOR = "build_operator";
    private static final String OPERATOR_SECRET = "operator-secret-long";
    private static final String VIEWER = "build_viewer";
    private static final String VIEWER_SECRET = "viewer-secret-long";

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

    @BeforeEach
    void seedTheNonOwners() {
        Instant now = Instant.now();
        if (users.findByLogin(OPERATOR).isEmpty()) {
            users.save(
                    UserAccount.local(
                            UUID.randomUUID(),
                            OPERATOR,
                            "Build Operator",
                            hasher.hash(OPERATOR_SECRET.toCharArray()),
                            now),
                    TenantId.STANDALONE,
                    Set.of(Role.OPERATOR),
                    now);
        }
        if (users.findByLogin(VIEWER).isEmpty()) {
            users.save(
                    UserAccount.local(
                            UUID.randomUUID(), VIEWER, "Build Viewer", hasher.hash(VIEWER_SECRET.toCharArray()), now),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    now);
        }
    }

    @Test
    void aRepositoryIsCreatedListedAndDeletedAndItsSecretsAreNeverAnswered() throws Exception {
        MockHttpSession owner = signIn();
        String body =
                "{\"url\":\"https://Git.Example.com/acme/widget.git\",\"username\":\"ops\",\"password\":\"hunter2\"}";

        mvc.perform(post("/api/v1/git-repositories")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.url").value("https://git.example.com/acme/widget.git"))
                .andExpect(jsonPath("$.username").value("ops"))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.privateKey").doesNotExist());

        mvc.perform(get("/api/v1/git-repositories").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].url").value("https://git.example.com/acme/widget.git"));

        mvc.perform(post("/api/v1/git-repositories")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NAME_TAKEN"));

        mvc.perform(post("/api/v1/git-repositories")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"ftp://git.example.com/a\",\"username\":\"ops\",\"password\":\"p\"}"))
                .andExpect(status().isBadRequest());

        String id = JsonPath.read(
                mvc.perform(get("/api/v1/git-repositories").session(owner))
                        .andReturn()
                        .getResponse()
                        .getContentAsString(),
                "$.records[0].id");
        mvc.perform(delete("/api/v1/git-repositories/{id}", id).session(owner).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/v1/git-repositories/{id}", id).session(owner).with(csrf()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/git-repositories").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records").isEmpty());
    }

    @Test
    void anSvnRepositoryIsRecordedWithItsOwnFieldsAndNeverAnswersTheSecret() throws Exception {
        MockHttpSession owner = signIn();
        String body = "{\"kind\":\"SVN\",\"svnUrl\":\"https://SVN.Example.com/acme/trunk\","
                + "\"svnUsername\":\"svn-ops\",\"password\":\"hunter2\",\"svnTrustAnchor\":\"anchor\"}";

        mvc.perform(post("/api/v1/git-repositories")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.kind").value("SVN"))
                .andExpect(jsonPath("$.svnUrl").value("https://svn.example.com/acme/trunk"))
                .andExpect(jsonPath("$.svnUsername").value("svn-ops"))
                .andExpect(jsonPath("$.svnTrustAnchor").value("anchor"))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.privateKey").doesNotExist());

        mvc.perform(get("/api/v1/git-repositories").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[?(@.kind == 'SVN')]").isNotEmpty());

        mvc.perform(post("/api/v1/git-repositories")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/v1/git-repositories")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"SVN\",\"svnUrl\":\"ftp://svn.example.com/a\","
                                + "\"svnUsername\":\"svn-ops\",\"password\":\"p\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void anOperatorListsButNotRecordsForgetsAndAnObserverSeesNothingAtAll() throws Exception {
        MockHttpSession owner = signIn();
        MockHttpSession operator = signIn(OPERATOR, OPERATOR_SECRET);
        MockHttpSession viewer = signIn(VIEWER, VIEWER_SECRET);

        mvc.perform(
                        post("/api/v1/git-repositories")
                                .session(owner)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"url\":\"https://git.example.com/acme.git\",\"username\":\"ops\",\"privateKey\":\"key\"}"))
                .andExpect(status().isCreated());

        mvc.perform(get("/api/v1/git-repositories").session(operator)).andExpect(status().isOk());
        mvc.perform(
                        post("/api/v1/git-repositories")
                                .session(operator)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"url\":\"https://other.example.com/a.git\",\"username\":\"ops\",\"password\":\"p\"}"))
                .andExpect(status().isForbidden());

        String id = JsonPath.read(
                mvc.perform(get("/api/v1/git-repositories").session(operator))
                        .andReturn()
                        .getResponse()
                        .getContentAsString(),
                "$.records[0].id");
        mvc.perform(delete("/api/v1/git-repositories/{id}", id)
                        .session(operator)
                        .with(csrf()))
                .andExpect(status().isForbidden());

        mvc.perform(get("/api/v1/git-repositories").session(viewer)).andExpect(status().isForbidden());
    }

    private MockHttpSession signIn() throws Exception {
        return signIn(ADMIN, ADMIN_SECRET);
    }

    private MockHttpSession signIn(String loginName, String password) throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/v1/login")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + loginName + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk());
        return session;
    }
}
