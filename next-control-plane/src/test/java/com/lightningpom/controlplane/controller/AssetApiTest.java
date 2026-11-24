package com.lightningpom.controlplane.controller;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.terminal.TerminalToken;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=sre_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret",
            "lightningpom.asset.credential-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
class AssetApiTest {

    private static final String DATABASE = "target/asset-api-test-" + UUID.randomUUID() + ".db";
    private static final String ADMIN = "sre_admin";
    private static final String ADMIN_SECRET = "first-operator-secret";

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

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private AssetStore assetStore;

    private static SshServer sshServer;
    private static int sshPort;

    @BeforeAll
    static void startAnSshServer() throws IOException {
        sshServer = SshServer.setUpDefaultServer();
        sshServer.setHost("127.0.0.1");
        sshServer.setPort(0);
        sshServer.setKeyPairProvider(
                new SimpleGeneratorHostKeyProvider(Path.of("target/asset-api-ssh-" + UUID.randomUUID() + ".ser")));
        sshServer.setPasswordAuthenticator((username, password, session) -> "probe-secret".equals(password));
        sshServer.start();
        sshPort = sshServer.getPort();
    }

    @AfterAll
    static void stopTheSshServer() throws IOException {
        if (sshServer != null) {
            sshServer.stop(true);
        }
    }

    @Test
    void anOwnerCanRecordAnAssetAndTheSecretNeverComesBack() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);

        String created = mvc.perform(post("/api/v1/assets")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"edge-1\",\"host\":\"10.0.0.1\",\"port\":22,\"username\":\"ops\","
                                + "\"password\":\"hunter2\",\"remark\":\"first box\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("edge-1"))
                .andExpect(jsonPath("$.authType").value("PASSWORD"))
                .andExpect(jsonPath("$.hostKeyFingerprint").value(nullValue()))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.secret").doesNotExist())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertFalse(created.contains("hunter2"), created);
        String id = JsonPath.read(created, "$.id");

        mvc.perform(get("/api/v1/assets").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[?(@.name == 'edge-1')].name", Matchers.hasItem("edge-1")))
                .andExpect(jsonPath("$.records[?(@.name == 'edge-1')].secret").doesNotExist())
                .andExpect(jsonPath("$.records[?(@.name == 'edge-1')].password").doesNotExist());
        mvc.perform(get("/api/v1/assets/{id}", id).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id));

        String stored = jdbc.queryForObject("SELECT secret_ciphertext FROM asset WHERE id = ?", String.class, id);
        assertTrue(stored.startsWith("v1:"), stored);
        assertFalse(stored.contains("hunter2"), stored);
    }

    @Test
    void theAssetListIsPagedWithAnExactTotal() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        create(admin, "bounded-1", "bounded-secret");
        create(admin, "bounded-2", "bounded-secret");

        mvc.perform(get("/api/v1/assets").session(admin).param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records", Matchers.hasSize(1)))
                .andExpect(jsonPath("$.size").value(1))
                .andExpect(jsonPath("$.current").value(1))
                .andExpect(jsonPath("$.total", Matchers.greaterThanOrEqualTo(2)))
                .andExpect(jsonPath("$.pages", Matchers.greaterThanOrEqualTo(2)));

        mvc.perform(get("/api/v1/assets").session(admin).param("current", "2").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records", Matchers.hasSize(1)))
                .andExpect(jsonPath("$.current").value(2));

        mvc.perform(get("/api/v1/assets").session(admin).param("size", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void editingWithoutASecretKeepsTheStoredCiphertext() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String created = create(admin, "edge-keep", "hunter2");
        String id = JsonPath.read(created, "$.id");
        String before = jdbc.queryForObject("SELECT secret_ciphertext FROM asset WHERE id = ?", String.class, id);

        mvc.perform(put("/api/v1/assets/{id}", id)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"edge-keep\",\"host\":\"10.0.0.9\",\"port\":2200,"
                                + "\"username\":\"ops\",\"remark\":\"moved\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.host").value("10.0.0.9"))
                .andExpect(jsonPath("$.port").value(2200));

        assertEquals(before, jdbc.queryForObject("SELECT secret_ciphertext FROM asset WHERE id = ?", String.class, id));
    }

    @Test
    void aSecondAssetWithTheSameNameIsRefused() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        create(admin, "edge-duplicate", "hunter2");

        mvc.perform(post("/api/v1/assets")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"edge-duplicate\",\"host\":\"10.0.0.2\",\"port\":22,"
                                + "\"username\":\"ops\",\"password\":\"hunter2\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NAME_TAKEN"));
    }

    @Test
    void aBadPortIsRefusedBeforeItReachesTheStore() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(post("/api/v1/assets")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"edge-port\",\"host\":\"10.0.0.3\",\"port\":0,"
                                + "\"username\":\"ops\",\"password\":\"hunter2\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void anotherTenantsAssetIdIsNotFound() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String created = create(admin, "edge-tenant", "hunter2");
        String id = JsonPath.read(created, "$.id");

        String tenant = JsonPath.read(
                mvc.perform(post("/api/v1/tenants")
                                .session(admin)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"displayName\":\"plant two\"}"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(),
                "$.tenant");
        mvc.perform(post("/api/v1/tenants/select")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + tenant + "\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/assets/{id}", id).session(admin))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void anOwnerGetsAOneTimeTicketForAPinnedAsset() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String created = create(admin, "edge-terminal", "hunter2");
        String id = JsonPath.read(created, "$.id");
        pin(id);

        String answer = mvc.perform(post("/api/v1/assets/{id}/terminal-ticket", id)
                        .session(admin)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticket").isString())
                .andExpect(jsonPath("$.wsPath").value("/api/v1/assets/" + id + "/terminal"))
                .andExpect(jsonPath("$.expiresAtEpochMillis").isNumber())
                .andReturn()
                .getResponse()
                .getContentAsString();

        String ticket = JsonPath.read(answer, "$.ticket");
        String digest =
                jdbc.queryForObject("SELECT token_digest FROM terminal_ticket WHERE asset_id = ?", String.class, id);
        assertEquals(TerminalToken.digest(ticket), digest);
        assertFalse(digest.equals(ticket), "the store must not keep the token itself");
    }

    @Test
    void anUnpinnedAssetRefusesTheTicket() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String created = create(admin, "edge-unpinned", "hunter2");
        String id = JsonPath.read(created, "$.id");

        mvc.perform(post("/api/v1/assets/{id}/terminal-ticket", id)
                        .session(admin)
                        .with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("HOST_KEY_UNPINNED"));
    }

    @Test
    void anOperatorMayReadAssetsButNotManageThem() throws Exception {
        UUID userId = UUID.randomUUID();
        users.save(
                UserAccount.local(
                        userId,
                        "asset-operator",
                        "Asset operator",
                        hasher.hash("operator-secret".toCharArray()),
                        Instant.now()),
                TenantId.STANDALONE,
                Set.of(Role.OPERATOR),
                Instant.now());
        MockHttpSession operator = signIn("asset-operator", "operator-secret");

        mvc.perform(get("/api/v1/assets").session(operator)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/assets")
                        .session(operator)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"edge-denied\",\"host\":\"10.0.0.4\",\"port\":22,"
                                + "\"username\":\"ops\",\"password\":\"hunter2\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        String created = create(signIn(ADMIN, ADMIN_SECRET), "edge-operator-ticket", "hunter2");
        String id = JsonPath.read(created, "$.id");
        pin(id);
        mvc.perform(post("/api/v1/assets/{id}/terminal-ticket", id)
                        .session(operator)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticket").isString());
    }

    private void pin(String id) {
        Asset asset = assetStore.find(TenantId.STANDALONE, UUID.fromString(id)).orElseThrow();
        assetStore.update(asset.pinHostKey("SHA-256:test", Instant.now(), "tester"), asset.updatedAt());
    }

    @Test
    void theProbeResetAndDeleteRoutesAreReachable() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String created = mvc.perform(post("/api/v1/assets")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"edge-ssh\",\"host\":\"127.0.0.1\",\"port\":" + sshPort
                                + ",\"username\":\"probe-user\",\"password\":\"probe-secret\"}"))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String id = JsonPath.read(created, "$.id");

        mvc.perform(post("/api/v1/assets/{id}/probe", id).session(admin).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hostKeyFingerprint").isString())
                .andExpect(jsonPath("$.pinnedNow").value(true));
        mvc.perform(get("/api/v1/assets/{id}", id).session(admin))
                .andExpect(jsonPath("$.hostKeyFingerprint").isString());

        mvc.perform(post("/api/v1/assets/{id}/host-key/reset", id)
                        .session(admin)
                        .with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/assets/{id}", id).session(admin))
                .andExpect(jsonPath("$.hostKeyFingerprint").value(nullValue()));

        mvc.perform(delete("/api/v1/assets/{id}", id).session(admin).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/assets/{id}", id).session(admin))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    private String create(MockHttpSession session, String name, String password) throws Exception {
        return mvc.perform(post("/api/v1/assets")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\",\"host\":\"10.0.0.1\",\"port\":22,"
                                + "\"username\":\"ops\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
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
