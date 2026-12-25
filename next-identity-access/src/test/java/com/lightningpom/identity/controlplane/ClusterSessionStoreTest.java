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
package com.lightningpom.identity.controlplane;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.SessionTokens;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.Session;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The operator session is a row in the shared database, not a map in one instance's memory (A-8).
 *
 * <p>The proof is deliberately split in two. The assembled context owns the JDBC-backed session store and its
 * schema, and a second repository built over the same datasource - the shape of another instance, which holds no
 * memory of this one - reads back a signed-in session's security context and registry token. Then the two ways
 * a session ends are driven through the real HTTP surface: logout deletes the row, and an eviction in the shared
 * {@link SessionRegistry} makes the instance holding the session invalidate and delete it on its next request.
 * Neither assertion can pass with the container's own sessions: a second instance would have nothing to read.
 *
 * <p>It switches engines the way {@code ClusterAssemblyTest} does - SQLite when
 * {@code lightningpom.test.mysql.url} is not set, real MySQL when it is - and the schema itself is {@code V45}, so
 * running it on SQLite is also the claim that the cluster reactor needs no external database to reach this path.
 * The users are created directly through the store with a fresh login per run: the test does not depend on a
 * bootstrap administrator or on a database that some earlier class left empty.
 */
// The web-slice suites run with the shared session auto-configuration excluded (see
// src/test/resources/application.properties); this is the suite that proves it, so it puts the exclusion
// back to front and runs against the real store.
@TestPropertySource(properties = "spring.autoconfigure.exclude=")
@ActiveProfiles("cluster")
@Tag("cluster-delivery")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ClusterSessionStoreTest {

    private static final String DATABASE = "target/cluster-session-" + UUID.randomUUID() + ".db";

    /**
     * The same first-operator properties the other cluster suites use. On the shared MySQL database the
     * bootstrap runner only acts when the account table is empty, so naming the same account here makes this
     * context's first start produce the account whichever class reached the empty database first - a class that
     * runs before {@code ClusterAssemblyTest} does not rob it of its bootstrap.
     */
    private static final String BOOTSTRAP_LOGIN = "cluster_admin";

    private static final String BOOTSTRAP_PASSWORD = "cluster-operator-secret";

    /** The cookie the container wrote before the store changed; application-cluster.yml keeps the name. */
    private static final String SESSION_COOKIE = "JSESSIONID";

    private static final String CSRF = "/api/v1/csrf";
    private static final String LOGIN = "/api/v1/login";
    private static final String SESSION = "/api/v1/session";
    private static final String LOGOUT = "/api/v1/logout";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("lightningpom.security.bootstrap-admin-login", () -> BOOTSTRAP_LOGIN);
        registry.add("lightningpom.security.bootstrap-admin-password", () -> BOOTSTRAP_PASSWORD);
        // This scenario is about the shared session store, not about audit anchoring; the cluster profile
        // requires a deployment to state its anchoring decision out loud, so say it here.
        registry.add("lightningpom.audit.anchoring", () -> "explicitly-disabled");
        registry.add("lightningpom.internal.token", () -> "cluster-test-token");

        String mysql = System.getProperty("lightningpom.test.mysql.url");
        if (mysql == null || mysql.isBlank()) {
            registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
            registry.add("spring.datasource.driver-class-name", () -> "org.sqlite.JDBC");
            return;
        }
        registry.add("spring.datasource.url", () -> mysql);
        registry.add(
                "spring.datasource.username", () -> System.getProperty("lightningpom.test.mysql.username", "root"));
        registry.add("spring.datasource.password", () -> System.getProperty("lightningpom.test.mysql.password", ""));
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcIndexedSessionRepository sessions;

    @Autowired
    private SessionRegistry registry;

    @Autowired
    private UserStore users;

    @Autowired
    private PasswordHasher hasher;

    @Autowired
    private Environment environment;

    @Test
    void theClusterDeliveryWiresTheSharedSessionStoreAndItsMigration() {
        assertEquals(
                JdbcIndexedSessionRepository.class,
                sessions.getClass(),
                "the cluster assembly is back on an in-memory session store, so a second instance cannot answer");
        assertEquals(
                "never",
                environment.getProperty("spring.session.jdbc.initialize-schema"),
                "Boot's initializer would create the schema as the runtime account - the DDL grant"
                        + " db/deploy/mysql-privileges.sql withholds; the tables are Flyway's V45");
        assertEquals(
                1,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '45' AND success = 1",
                        Integer.class),
                "V45 did not reach this database");
        assertNotNull(
                jdbc.queryForObject("SELECT COUNT(*) FROM SPRING_SESSION_ATTRIBUTES", Integer.class),
                "the attribute table V45 creates is not readable, so the store has no schema");
    }

    @Test
    void aSignedInSessionIsReadableByASecondInstance() throws Exception {
        User user = createUser();
        Browser browser = Browser.start();
        String sessionId = signIn(browser, user);

        assertEquals(
                1,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM operator_session WHERE user_id = ?",
                        Integer.class,
                        user.id().toString()),
                "signing in did not write the shared registry row");
        assertEquals(
                user.id().toString(),
                jdbc.queryForObject(
                        "SELECT PRINCIPAL_NAME FROM SPRING_SESSION WHERE SESSION_ID = ?", String.class, sessionId),
                "the session row's principal index is not the 36-character id: MySQL's VARCHAR(100) column would"
                        + " refuse the save once the value exceeded it, and Spring Session's lookup by principal"
                        + " would then disagree with the account this session names");

        JdbcIndexedSessionRepository elsewhere = secondInstance();
        Session shared = elsewhere.findById(sessionId);
        assertNotNull(shared, "a second instance cannot find the session the first one signed in");
        assertEquals(sessionId, shared.getId(), "the cookie names the row the second instance reads, not a copy of it");
        assertEquals(
                user.id().toString(),
                JsonPath.read(get(browser, SESSION), "$.id"),
                "the first instance answered the session read from the row it just wrote");

        SecurityContext context = assertInstanceOf(
                SecurityContext.class,
                shared.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY),
                "the security context is not in the shared session, so a second instance would answer 401");
        Principal principal =
                assertInstanceOf(Principal.class, context.getAuthentication().getPrincipal());
        assertEquals(user.id().toString(), principal.id(), "the serialized principal names a different account");
        assertEquals(TenantId.STANDALONE, principal.tenant(), "the serialized principal lost the tenant");
        String token = assertInstanceOf(
                String.class,
                shared.getAttribute(SessionTokens.ATTRIBUTE),
                "the registry token is not in the shared session, so the holder cannot vouch for it after a failover");
        assertTrue(registry.isLive(SessionTokens.digestOf(token)), "the shared row and the shared session disagree");
    }

    @Test
    void logoutEndsTheSessionForEveryInstanceAndItsRegistryRow() throws Exception {
        User user = createUser();
        Browser browser = Browser.start();
        String sessionId = signIn(browser, user);

        JdbcIndexedSessionRepository elsewhere = secondInstance();
        assertNotNull(elsewhere.findById(sessionId), "the session was not in the shared store before logout");

        assertEquals(204, logout(browser).statusCode(), "logout no longer answers 204");

        assertNull(
                elsewhere.findById(sessionId),
                "the session row outlived logout, so another instance could still read it");
        assertEquals(
                0,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM operator_session WHERE user_id = ?",
                        Integer.class,
                        user.id().toString()),
                "the registry row outlived logout");
        assertEquals(
                401, send(browser, HttpRequest.newBuilder(uri(SESSION)).GET()).statusCode());
    }

    @Test
    void anEvictionInTheRegistryReachesTheInstanceHoldingTheSession() throws Exception {
        User user = createUser();
        Browser browser = Browser.start();
        String sessionId = signIn(browser, user);

        assertEquals(1, registry.revokeAll(user.id()), "the eviction named a session the registry does not hold");

        assertEquals(
                401,
                send(browser, HttpRequest.newBuilder(uri(SESSION)).GET()).statusCode(),
                "a session whose registry row is gone was still accepted");
        assertEquals(
                0,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM SPRING_SESSION WHERE SESSION_ID = ?", Integer.class, sessionId),
                "the eviction was not carried into the session store, so the id the first instance still holds"
                        + " would work at the next instance the browser reaches");
        assertNull(secondInstance().findById(sessionId), "the invalidated session is still readable elsewhere");
    }

    /**
     * V45's unregistered counterpart is the unique index on SESSION_ID, and this is the collision that proves it
     * exists on the engine this run uses (the SQLite cluster path included): the repository finds a session by
     * that column, so two rows sharing it would make the lookup order-dependent rather than unique.
     */
    @Test
    void aSecondRowCannotReuseTheSameSessionId() {
        String sessionId = UUID.randomUUID().toString();
        insertSession(sessionId);
        try {
            assertThrows(
                    DataAccessException.class,
                    () -> insertSession(sessionId),
                    "two session rows share SESSION_ID on this engine - the lookup is not unique");
        } finally {
            jdbc.update("DELETE FROM SPRING_SESSION WHERE SESSION_ID = ?", sessionId);
        }
    }

    // -- the two instances ---------------------------------------------------------------------------------

    /**
     * Another instance's view: a repository over the same datasource, built the way the auto-configuration
     * builds the bean (same table, same Java-serialization conversion service), holding no session in memory.
     */
    private JdbcIndexedSessionRepository secondInstance() {
        return new JdbcIndexedSessionRepository(
                new JdbcTemplate(dataSource), new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
    }

    // -- operator HTTP -------------------------------------------------------------------------------------

    private String signIn(Browser browser, User user) throws Exception {
        Csrf csrf = csrf(browser);
        HttpResponse<String> response = send(
                browser,
                HttpRequest.newBuilder(uri(LOGIN))
                        .header("Content-Type", "application/json")
                        .header(csrf.headerName(), csrf.token())
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"loginName\":\"" + user.login() + "\",\"password\":\"" + user.password() + "\"}")));
        assertEquals(200, response.statusCode(), response.body());
        return browser.sessionId();
    }

    private HttpResponse<String> logout(Browser browser) throws Exception {
        Csrf csrf = csrf(browser);
        return send(
                browser,
                HttpRequest.newBuilder(uri(LOGOUT))
                        .header(csrf.headerName(), csrf.token())
                        .POST(HttpRequest.BodyPublishers.noBody()));
    }

    private Csrf csrf(Browser browser) throws Exception {
        HttpResponse<String> response =
                send(browser, HttpRequest.newBuilder(uri(CSRF)).GET());
        assertEquals(200, response.statusCode(), response.body());
        return new Csrf(JsonPath.read(response.body(), "$.token"), JsonPath.read(response.body(), "$.headerName"));
    }

    private String get(Browser browser, String path) throws Exception {
        HttpResponse<String> response =
                send(browser, HttpRequest.newBuilder(uri(path)).GET());
        assertEquals(200, response.statusCode(), response.body());
        return response.body();
    }

    private HttpResponse<String> send(Browser browser, HttpRequest.Builder request) throws Exception {
        return browser.client()
                .send(
                        request.timeout(Duration.ofSeconds(30)).build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    // -- fixtures ------------------------------------------------------------------------------------------

    private User createUser() {
        UUID id = UUID.randomUUID();
        String login = "session_" + id.toString().substring(0, 8);
        String password = "secret-" + id.toString().substring(0, 8);
        users.save(
                UserAccount.local(id, login, "Session Probe", hasher.hash(password.toCharArray()), Instant.now()),
                TenantId.STANDALONE,
                Set.of(Role.OBSERVER),
                Instant.now());
        return new User(id, login, password);
    }

    private void insertSession(String sessionId) {
        long now = Instant.now().toEpochMilli();
        jdbc.update(
                "INSERT INTO SPRING_SESSION (PRIMARY_ID, SESSION_ID, CREATION_TIME, LAST_ACCESS_TIME,"
                        + " MAX_INACTIVE_INTERVAL, EXPIRY_TIME, PRINCIPAL_NAME) VALUES (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID().toString(),
                sessionId,
                now,
                now,
                1800,
                now + 1_800_000L,
                null);
    }

    private record User(UUID id, String login, String password) {}

    private record Csrf(String token, String headerName) {}

    /** A browser: the cookie jar is what carries the session id between requests, not a test-side session. */
    private record Browser(HttpClient client, CookieManager jars) {

        private static Browser start() {
            CookieManager jars = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
            HttpClient client = HttpClient.newBuilder()
                    .cookieHandler(jars)
                    .connectTimeout(Duration.ofSeconds(20))
                    .build();
            return new Browser(client, jars);
        }

        /**
         * The session id the cookie names. {@code DefaultCookieSerializer} Base64-encodes the id (its
         * {@code useBase64Encoding} default), so the row key is the decoded value rather than the characters the
         * browser stores - decoding here is the client side of the same contract the resolver implements.
         */
        private String sessionId() {
            String encoded = jars.getCookieStore().getCookies().stream()
                    .filter(cookie -> SESSION_COOKIE.equals(cookie.getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("sign-in answered without a " + SESSION_COOKIE + " cookie"))
                    .getValue();
            return new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
        }
    }
}
