package com.lightningpom.controlplane.controller;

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
import com.lightningpom.core.alert.AlertEvent;
import com.lightningpom.core.alert.AlertEventState;
import com.lightningpom.core.alert.AlertStateStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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

/**
 * The channel and event doors over HTTP, on the real SQLite adapter.
 *
 * <p>A channel is a credential, so the boundary claims matter most here: the answer carries an endpoint
 * hint and never the sealed envelope or a decrypted field, a change replaces the whole config, deletion
 * takes it off the list, another tenant neither sees nor deletes it, and the observer role can read but
 * not write. The event list is the same row-scope story on the transition log: own tenant only.
 */
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=sre_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret"
        })
class AlertChannelsApiTest {

    private static final String DATABASE = "target/alert-channels-api-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    private static final String ADMIN = "sre_admin";
    private static final String ADMIN_SECRET = "first-operator-secret";
    private static final String VIEWER = "alert_channels_viewer";
    private static final String VIEWER_SECRET = "a-viewer-secret-long-enough";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private UserStore users;

    @Autowired
    private PasswordHasher hasher;

    @Autowired
    private AlertStateStore states;

    @Test
    void aChannelTravelsCreateListUpdateDeleteAndItsSecretNeverLeavesTheBoundary() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        TenantId first = enterNewTenant(admin, "channel tenant one " + UUID.randomUUID());
        TenantId second = enterNewTenant(admin, "channel tenant two " + UUID.randomUUID());
        select(admin, first);

        MvcResult created = mvc.perform(post("/api/v1/alert-channels")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(channelJson("ops-webhook", "https://hooks.example.com/one", "sign-me-secret")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("ops-webhook"))
                .andExpect(jsonPath("$.kind").value("WEBHOOK"))
                .andExpect(jsonPath("$.provider").value("GENERIC"))
                .andExpect(jsonPath("$.enabled").value(true))
                .andReturn();
        String body = created.getResponse().getContentAsString();
        assertFalse(body.contains("sign-me-secret"), "the signed answer must not carry the signing secret");
        assertFalse(body.contains("sealed") || body.contains("ciphertext"), "no envelope on the wire");
        Matcher id = Pattern.compile("\"id\":\"([0-9a-f-]{36})\"").matcher(body);
        assertTrue(id.find(), "the created channel answer carries its id");
        String channelId = id.group(1);

        mvc.perform(get("/api/v1/alert-channels").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(1));
        mvc.perform(get("/api/v1/alert-channels?q=ops").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1));

        mvc.perform(put("/api/v1/alert-channels/" + channelId)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(channelJson("ops-webhook-quiet", "https://hooks.example.com/two", "sign-me-too")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("ops-webhook-quiet"))
                .andExpect(jsonPath("$.endpointHint").value("hooks.example.com"));

        select(admin, second);
        mvc.perform(get("/api/v1/alert-channels").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(0));
        mvc.perform(delete("/api/v1/alert-channels/" + channelId).session(admin).with(csrf()))
                .andExpect(status().isNotFound());

        select(admin, first);
        mvc.perform(delete("/api/v1/alert-channels/" + channelId).session(admin).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/alert-channels").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(0));
    }

    @Test
    void theEventListIsOwnTenantOnlyAndCanBeFilteredToItsRule() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        TenantId first = enterNewTenant(admin, "event tenant one " + UUID.randomUUID());
        TenantId second = enterNewTenant(admin, "event tenant two " + UUID.randomUUID());
        select(admin, first);

        Instant now = Instant.now();
        UUID ruleId = UUID.randomUUID();
        states.append(new AlertEvent(
                UUID.randomUUID(),
                first,
                ruleId,
                "agent-1",
                AlertEventState.FIRING,
                "12",
                "10",
                false,
                now,
                "evaluator-a"));
        states.append(new AlertEvent(
                UUID.randomUUID(),
                second,
                UUID.randomUUID(),
                "agent-2",
                AlertEventState.RESOLVED,
                "3",
                "10",
                false,
                now,
                "evaluator-b"));

        mvc.perform(get("/api/v1/alert-events").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(1))
                .andExpect(jsonPath("$.records[0].targetKey").value("agent-1"))
                .andExpect(jsonPath("$.records[0].state").value("FIRING"));
        mvc.perform(get("/api/v1/alert-events?ruleId=" + ruleId).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(1));

        select(admin, second);
        mvc.perform(get("/api/v1/alert-events").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(1))
                .andExpect(jsonPath("$.records[0].targetKey").value("agent-2"));
    }

    @Test
    void anObserverReadsButCannotWriteChannelsOrEvents() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        TenantId tenant = enterNewTenant(admin, "channel tenant " + UUID.randomUUID());
        select(admin, tenant);

        MockHttpSession viewer = signInViewer(tenant);
        mvc.perform(get("/api/v1/alert-channels").session(viewer)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/alert-events").session(viewer)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/alert-channels")
                        .session(viewer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(channelJson("observer-forbidden", "https://hooks.example.com/x", "sign-me-secret")))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/alert-channels/" + UUID.randomUUID())
                        .session(viewer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(channelJson("observer-forbidden", "https://hooks.example.com/x", "sign-me-secret")))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/alert-channels/" + UUID.randomUUID())
                        .session(viewer)
                        .with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    void anAnonymousCallIsRefused() throws Exception {
        mvc.perform(get("/api/v1/alert-channels")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/alert-events")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/alert-channels")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(channelJson("anonymous", "https://hooks.example.com/x", "sign-me-secret")))
                .andExpect(status().isUnauthorized());
    }

    private static String channelJson(String name, String url, String signingSecret) {
        String webhook = "{\"url\":\"" + url + "\"";
        if (signingSecret != null) {
            webhook += ",\"signingSecret\":\"" + signingSecret + "\"";
        }
        webhook += "}";
        return "{\"name\":\"" + name + "\",\"kind\":\"WEBHOOK\",\"webhook\":" + webhook + "}";
    }

    private void select(MockHttpSession session, TenantId tenant) throws Exception {
        mvc.perform(post("/api/v1/tenants/select")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + tenant + "\"}"))
                .andExpect(status().isOk());
    }

    private TenantId enterNewTenant(MockHttpSession admin, String displayName) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/tenants")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"" + displayName + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        Object tenant = JsonPath.read(result.getResponse().getContentAsString(), "$.tenant");
        return new TenantId(UUID.fromString(String.valueOf(tenant)));
    }

    private MockHttpSession signInViewer(TenantId tenant) throws Exception {
        if (users.findByLogin(VIEWER).isEmpty()) {
            users.save(
                    UserAccount.local(
                            UUID.randomUUID(),
                            VIEWER,
                            "Alert Channels Viewer",
                            hasher.hash(VIEWER_SECRET.toCharArray()),
                            Instant.now()),
                    tenant,
                    Set.of(Role.OBSERVER),
                    Instant.now());
        }
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/v1/login")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + VIEWER + "\",\"password\":\"" + VIEWER_SECRET
                                + "\",\"tenant\":\"" + tenant + "\"}"))
                .andExpect(status().isOk());
        return session;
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

    static {
        try {
            Files.deleteIfExists(Path.of("target/alert-channels-api-test.db"));
        } catch (IOException cleaned) {
            throw new ExceptionInInitializerError(cleaned);
        }
    }
}
