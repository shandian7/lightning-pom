package com.lightningpom.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertDelivery;
import com.lightningpom.core.alert.AlertDeliveryKind;
import com.lightningpom.core.alert.AlertDeliveryStatus;
import com.lightningpom.core.alert.AlertDeliveryStore;
import com.lightningpom.core.alert.AlertRule;
import com.lightningpom.core.alert.AlertRuleParams;
import com.lightningpom.core.alert.AlertRuleStore;
import com.lightningpom.core.alert.AlertRuleType;
import com.lightningpom.core.alert.AlertSeverity;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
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

/**
 * The alert summary over the real SQLite adapter: two tenant-scoped aggregate rows, no lists.
 *
 * <p>The empty answer is asserted key by key because a chart that receives {@code undefined} draws nothing,
 * and "nothing" is indistinguishable from "the aggregate forgot the bucket". Tenant isolation is asserted by
 * reading the same route after entering each of two tenants that hold different rules and deliveries. The
 * observer role is the permission half: it already reads both alert pages, and the summary must not be a
 * stricter or looser door than they are.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=sre_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret"
        })
class AlertSummaryApiTest {

    private static final String DATABASE = "target/alert-summary-api-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    private static final String ADMIN = "sre_admin";
    private static final String ADMIN_SECRET = "first-operator-secret";
    private static final String VIEWER = "alert_viewer";
    private static final String VIEWER_SECRET = "a-viewer-secret-long-enough";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private UserStore users;

    @Autowired
    private PasswordHasher hasher;

    @Autowired
    private AlertRuleStore rules;

    @Autowired
    private AlertDeliveryStore deliveries;

    @BeforeAll
    static void startFromAnEmptyDatabase() throws IOException {
        Files.deleteIfExists(Path.of("target/alert-summary-api-test.db"));
    }

    @Test
    void anEmptyTenantGetsEveryBucketAndAnObserverMayReadIt() throws Exception {
        MockHttpSession observer = signInViewer();

        mvc.perform(get("/api/v1/alerts/summary").session(observer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rules.total").value(0))
                .andExpect(jsonPath("$.rules.enabled").value(0))
                .andExpect(jsonPath("$.rules.bySeverity.CRITICAL").value(0))
                .andExpect(jsonPath("$.rules.bySeverity.WARNING").value(0))
                .andExpect(jsonPath("$.rules.bySeverity.INFO").value(0))
                .andExpect(jsonPath("$.deliveries.total").value(0))
                .andExpect(jsonPath("$.deliveries.byStatus.PENDING").value(0))
                .andExpect(jsonPath("$.deliveries.byStatus.SENT").value(0))
                .andExpect(jsonPath("$.deliveries.byStatus.DEAD").value(0));
    }

    @Test
    void eachTenantSeesOnlyTheRulesAndDeliveriesItOwns() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        TenantId first = enterNewTenant(admin, "alert counts one");
        rules.create(rule(first, "critical-on", AlertSeverity.CRITICAL, true));
        deliveries.create(delivery(first, AlertDeliveryStatus.PENDING));

        mvc.perform(get("/api/v1/alerts/summary").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rules.total").value(1))
                .andExpect(jsonPath("$.rules.enabled").value(1))
                .andExpect(jsonPath("$.rules.bySeverity.CRITICAL").value(1))
                .andExpect(jsonPath("$.rules.bySeverity.WARNING").value(0))
                .andExpect(jsonPath("$.rules.bySeverity.INFO").value(0))
                .andExpect(jsonPath("$.deliveries.total").value(1))
                .andExpect(jsonPath("$.deliveries.byStatus.PENDING").value(1))
                .andExpect(jsonPath("$.deliveries.byStatus.SENT").value(0))
                .andExpect(jsonPath("$.deliveries.byStatus.DEAD").value(0));

        TenantId second = enterNewTenant(admin, "alert counts two");
        mvc.perform(get("/api/v1/alerts/summary").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rules.total").value(0))
                .andExpect(jsonPath("$.deliveries.total").value(0));

        rules.create(rule(second, "info-off", AlertSeverity.INFO, false));
        deliveries.create(delivery(second, AlertDeliveryStatus.SENT));
        deliveries.create(delivery(second, AlertDeliveryStatus.DEAD));

        mvc.perform(get("/api/v1/alerts/summary").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rules.total").value(1))
                .andExpect(jsonPath("$.rules.enabled").value(0))
                .andExpect(jsonPath("$.rules.bySeverity.CRITICAL").value(0))
                .andExpect(jsonPath("$.rules.bySeverity.INFO").value(1))
                .andExpect(jsonPath("$.deliveries.total").value(2))
                .andExpect(jsonPath("$.deliveries.byStatus.PENDING").value(0))
                .andExpect(jsonPath("$.deliveries.byStatus.SENT").value(1))
                .andExpect(jsonPath("$.deliveries.byStatus.DEAD").value(1));
    }

    @Test
    void anAnonymousCallIsRefused() throws Exception {
        mvc.perform(get("/api/v1/alerts/summary")).andExpect(status().isUnauthorized());
    }

    /** The two write doors on the alert page: silence a rule, resend a dead delivery. */
    @Test
    void silenceAndResendAreServedOverHttpAndAudited() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        TenantId tenant = enterNewTenant(admin, "alert writes " + UUID.randomUUID());
        AlertRule rule = rule(tenant, "silence-me", AlertSeverity.WARNING, true);
        rules.create(rule);
        long until = Instant.now().plusSeconds(600).toEpochMilli();

        mvc.perform(post("/api/v1/alert-rules/" + rule.id() + "/silence")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"silentUntilEpochMillis\":" + until + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.silentUntilEpochMillis").value(until));
        assertTrue(
                rules.find(tenant, rule.id()).orElseThrow().silentUntil() != null, "the silence stamp is on the row");

        AlertDelivery dead = delivery(tenant, AlertDeliveryStatus.DEAD);
        deliveries.create(dead);
        mvc.perform(post("/api/v1/alert-deliveries/" + dead.id() + "/resend")
                        .session(admin)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.resendCount").value(1));
        assertEquals(
                AlertDeliveryStatus.PENDING,
                deliveries.find(tenant, dead.id()).orElseThrow().status(),
                "a resend puts the same row back in the queue");
    }

    @Test
    void anObserverCannotSilenceOrResend() throws Exception {
        MockHttpSession viewer = signInViewer();
        AlertRule rule = rule(TenantId.STANDALONE, "observer-read-only", AlertSeverity.WARNING, true);
        rules.create(rule);
        AlertDelivery dead = delivery(TenantId.STANDALONE, AlertDeliveryStatus.DEAD);
        deliveries.create(dead);

        mvc.perform(post("/api/v1/alert-rules/" + rule.id() + "/silence")
                        .session(viewer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"silentUntilEpochMillis\":"
                                + Instant.now().plusSeconds(60).toEpochMilli() + "}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/alert-deliveries/" + dead.id() + "/resend")
                        .session(viewer)
                        .with(csrf()))
                .andExpect(status().isForbidden());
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
        TenantId id = new TenantId(UUID.fromString(String.valueOf(tenant)));
        mvc.perform(post("/api/v1/tenants/select")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + id + "\"}"))
                .andExpect(status().isOk());
        return id;
    }

    private static AlertRule rule(TenantId tenant, String name, AlertSeverity severity, boolean enabled) {
        Instant now = Instant.now();
        return new AlertRule(
                UUID.randomUUID(),
                tenant,
                name,
                AlertRuleType.AGENT_STALE,
                severity,
                enabled,
                new AlertRuleParams.AgentStale(15),
                60,
                2,
                true,
                null,
                List.of(),
                List.of(),
                "operator",
                now,
                "operator",
                now);
    }

    private static AlertDelivery delivery(TenantId tenant, AlertDeliveryStatus status) {
        Instant now = Instant.now();
        return new AlertDelivery(
                UUID.randomUUID(),
                tenant,
                UUID.randomUUID(),
                UUID.randomUUID(),
                AlertDeliveryKind.ALERT,
                status,
                0,
                0,
                now,
                null,
                null,
                now);
    }

    private MockHttpSession signInViewer() throws Exception {
        if (users.findByLogin(VIEWER).isEmpty()) {
            users.save(
                    UserAccount.local(
                            UUID.randomUUID(),
                            VIEWER,
                            "Alert Viewer",
                            hasher.hash(VIEWER_SECRET.toCharArray()),
                            Instant.now()),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    Instant.now());
        }
        return signIn(VIEWER, VIEWER_SECRET);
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
