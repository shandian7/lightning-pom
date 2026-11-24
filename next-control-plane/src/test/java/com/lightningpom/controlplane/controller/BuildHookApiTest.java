package com.lightningpom.controlplane.controller;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildHookSignature;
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
 * The webhook door over real HTTP: the operator's two routes need a session and a role, the public one needs
 * neither but does need the hook's own signature.
 *
 * <p>The public door is the reason this class exists as a full-context test rather than a unit one. A
 * {@code permitAll()} line and a CSRF carve-out are two separate edits in a security chain, and a controller
 * unit test cannot see either: an anonymous POST that reaches the receiver and is refused for its signature
 * (401, not 401-from-authentication-entry-point or 403-from-CSRF) is the evidence that both are in place.
 * A valid delivery's 202 belongs to {@link BuildHookReceiverControllerTest}, whose fake runner does not need
 * a live WebSocket session.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=hook_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret"
        })
class BuildHookApiTest {

    private static final String DATABASE = "target/build-hook-api-test-" + UUID.randomUUID() + ".db";
    private static final String ADMIN = "hook_admin";
    private static final String ADMIN_SECRET = "first-operator-secret";
    private static final String VIEWER = "hook_viewer";
    private static final String VIEWER_SECRET = "viewer-secret-long";
    private static final String SECRET = "0123456789abcdef";
    private static final String BODY = "{\"ref\":\"refs/heads/main\"}";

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
    void seedTheObserver() {
        if (users.findByLogin(VIEWER).isEmpty()) {
            users.save(
                    UserAccount.local(
                            UUID.randomUUID(),
                            VIEWER,
                            "Hook Viewer",
                            hasher.hash(VIEWER_SECRET.toCharArray()),
                            Instant.now()),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    Instant.now());
        }
    }

    @Test
    void settingAndClearingTheDoorNeedsAnEntitledSession() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        MockHttpSession viewer = signIn(VIEWER, VIEWER_SECRET);
        String configId = createConfig(owner);

        mvc.perform(put("/api/v1/build-configs/{id}/hook", configId)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"secret\":\"" + SECRET + "\"}"))
                .andExpect(status().isUnauthorized());

        mvc.perform(put("/api/v1/build-configs/{id}/hook", configId)
                        .session(viewer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"secret\":\"" + SECRET + "\"}"))
                .andExpect(status().isForbidden());

        mvc.perform(put("/api/v1/build-configs/{id}/hook", configId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"secret\":\"short\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        mvc.perform(put("/api/v1/build-configs/{id}/hook", configId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"secret\":\"" + SECRET + "\"}"))
                .andExpect(status().isNoContent());

        mvc.perform(delete("/api/v1/build-configs/{id}/hook", configId)
                        .session(viewer)
                        .with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/build-configs/{id}/hook", configId)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isNoContent());
    }

    @Test
    void thePublicDoorIsAnonymousButNotUnsigned() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String configId = createConfig(owner);

        // No door installed yet: an outsider cannot tell that apart from a configuration that does not exist.
        mvc.perform(post("/api/v1/build-hooks/" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BODY))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/build-hooks/{id}", configId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BODY))
                .andExpect(status().isNotFound());

        mvc.perform(put("/api/v1/build-configs/{id}/hook", configId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"secret\":\"" + SECRET + "\"}"))
                .andExpect(status().isNoContent());

        // No session, no CSRF token, no signature: the request reached the receiver and it answered 401 with
        // the hook's own code. A missing permitAll or a live CSRF guard would have answered 401/403 with a
        // different body before this method ever ran.
        mvc.perform(post("/api/v1/build-hooks/{id}", configId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BODY))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BUILD_HOOK_REJECTED"));

        // A correct HMAC over a stale timestamp is a replay, even though its bytes verify.
        long stale = Instant.now().getEpochSecond() - BuildHookSignature.WINDOW_SECONDS - 10;
        mvc.perform(post("/api/v1/build-hooks/{id}", configId)
                        .header("X-LightningPom-Timestamp", Long.toString(stale))
                        .header("X-LightningPom-Signature", BuildHookSignature.sign(SECRET, stale, BODY))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BODY))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BUILD_HOOK_REJECTED"));

        // A body swapped after signing is refused with the same shape.
        long now = Instant.now().getEpochSecond();
        mvc.perform(post("/api/v1/build-hooks/{id}", configId)
                        .header("X-LightningPom-Timestamp", Long.toString(now))
                        .header("X-LightningPom-Signature", BuildHookSignature.sign(SECRET, now, BODY))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ref\":\"refs/heads/dev\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BUILD_HOOK_REJECTED"));
    }

    private String createConfig(MockHttpSession owner) throws Exception {
        String unique = UUID.randomUUID().toString().substring(0, 8);
        String repository = mvc.perform(post("/api/v1/git-repositories")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"https://git.example.com/acme/widget-" + unique + ".git\","
                                + "\"username\":\"ops\",\"password\":\"hunter2\"}"))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String repositoryId = JsonPath.read(repository, "$.id");
        String name = "hooked-" + UUID.randomUUID();
        String created = mvc.perform(post("/api/v1/build-configs")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\",\"repositoryId\":\"" + repositoryId
                                + "\",\"branch\":\"main\",\"buildCommand\":\"mvn -B package\","
                                + "\"artifactPaths\":[\"target/app.jar\"],\"retentionDays\":14}"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        return JsonPath.read(created, "$.id");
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
