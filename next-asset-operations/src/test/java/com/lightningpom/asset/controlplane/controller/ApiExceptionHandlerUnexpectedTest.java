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
package com.lightningpom.asset.controlplane.controller;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.lightningpom.platform.controlplane.controller.BaseApiExceptionHandler;
import com.lightningpom.platform.controlplane.error.ErrorView;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.stereotype.Controller;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.server.ResponseStatusException;

/**
 * The catch-all's contract: a bug's caller reads one sentence, and the stack - including whatever a store
 * was carrying when it failed - stays in the log.
 *
 * <p>The SQL failure is raised through MockMvc rather than by calling {@link ApiExceptionHandler#unexpected}
 * directly, because a future advice that answers {@code DataAccessException} with a "friendlier" message
 * would win inside Spring and leave a direct call green. That is exactly the regression this class exists
 * to catch, so the failure has to travel the same path a request does.
 */
class ApiExceptionHandlerUnexpectedTest {

    private static final String GENERIC = "the request failed; the server log has the reason";

    private final ListAppender<ILoggingEvent> capture = new ListAppender<>();

    private final Logger logger = (Logger) LoggerFactory.getLogger(BaseApiExceptionHandler.class);

    @BeforeEach
    void attachCapture() {
        capture.start();
        logger.addAppender(capture);
        // This suite builds its own MockMvc rather than through the Spring test context, so the request
        // attributes a standalone setup leaves behind would leak into the next test on the same thread and
        // make a direct advice call look like it had a request to name.
        RequestContextHolder.resetRequestAttributes();
    }

    @AfterEach
    void detachCapture() {
        logger.detachAppender(capture);
        capture.stop();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void aSqlFailureLeavesTheCallerWithTheGenericSentenceAndTheLogWithTheStack() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new BoomController())
                .setControllerAdvice(advices())
                .build();

        mvc.perform(get("/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.error").value(GENERIC))
                .andExpect(content().string(not(containsString("Table"))))
                .andExpect(content().string(not(containsString("select"))))
                .andExpect(content().string(not(containsString("agent"))));

        ILoggingEvent event = lastEvent();
        assertEquals(Level.ERROR, event.getLevel(), "a bug is an error, not an info line");
        assertTrue(
                event.getFormattedMessage().contains("GET /boom"),
                "the line has to name the request it failed: " + event.getFormattedMessage());
        assertNotNull(event.getThrowableProxy(), "the stack must be attached, not just the sentence");
        String stack = ThrowableProxyUtil.asString(event.getThrowableProxy());
        assertTrue(stack.contains("BadSqlGrammarException"), stack);
        assertTrue(stack.contains("Table 'agent' doesn't exist"), stack);
    }

    @Test
    void aDeclaredInternalStatusDoesNotRepeatItsReasonToTheCaller() {
        ResponseEntity<ErrorView> answer = new BaseApiExceptionHandler()
                .declaredStatus(new ResponseStatusException(
                        HttpStatus.INTERNAL_SERVER_ERROR, "select * from agent where id = 'a-1'"));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, answer.getStatusCode());
        assertEquals(GENERIC, answer.getBody().error());
        assertEquals("INTERNAL_ERROR", answer.getBody().code());

        ILoggingEvent event = lastEvent();
        assertEquals(Level.ERROR, event.getLevel());
        assertTrue(
                event.getFormattedMessage().contains("an unbound context"),
                "a direct call has no request to name, and says so: " + event.getFormattedMessage());
        assertNotNull(event.getThrowableProxy());
        assertTrue(
                ThrowableProxyUtil.asString(event.getThrowableProxy()).contains("select * from agent"),
                "the reason still has to reach the log");
    }

    @Test
    void anUpstreamUnavailableStatusStillExplainsItself() {
        ResponseEntity<ErrorView> answer = new BaseApiExceptionHandler()
                .declaredStatus(new ResponseStatusException(
                        HttpStatus.SERVICE_UNAVAILABLE, "the OIDC provider is not reachable"));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, answer.getStatusCode());
        assertEquals("the OIDC provider is not reachable", answer.getBody().error());
        assertEquals("SSO_UNAVAILABLE", answer.getBody().code());
        assertTrue(capture.list.isEmpty(), "an upstream refusal is not the catch-all's error: " + capture.list);
    }

    private ILoggingEvent lastEvent() {
        assertFalse(capture.list.isEmpty(), "the handler logged nothing");
        return capture.list.getLast();
    }

    /**
     * Every advice the application registers, discovered rather than listed: a new advice that answers a
     * store failure has to be part of the same HTTP pipeline this test exercises, or the test would keep
     * passing while the application answered differently.
     */
    private static Object[] advices() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestControllerAdvice.class));
        List<Object> instances = new ArrayList<>();
        // Both packages: the catch-all and the transport-error handlers live in the shared starter, while
        // this service's domain advices live beside the controllers. Scanning only the local package left
        // the catch-all unregistered, so a store failure escaped as a raw ServletException instead
        // of the generic sentence this class is about.
        for (String basePackage : new String[] {
            "com.lightningpom.asset.controlplane.controller", "com.lightningpom.platform.controlplane.controller"
        }) {
            for (BeanDefinition candidate : scanner.findCandidateComponents(basePackage)) {
                try {
                    instances.add(Class.forName(candidate.getBeanClassName())
                            .getDeclaredConstructor()
                            .newInstance());
                } catch (ReflectiveOperationException impossible) {
                    throw new IllegalStateException(
                            "cannot instantiate advice " + candidate.getBeanClassName(), impossible);
                }
            }
        }
        assertTrue(
                instances.size() >= 6,
                "the scan found " + instances.size() + " advices; expected the advice layer this package carries");
        return instances.toArray();
    }

    /**
     * A route whose only job is to fail the way a store fails when the schema is wrong. It is annotated
     * {@code @Controller} rather than {@code @RestController} on purpose: this is a test fixture, not a
     * route the application serves, and the surface inventories scan the package for {@code @RestController}.
     * Spring's handler mapping treats the two the same for this purpose.
     */
    @Controller
    static class BoomController {

        @GetMapping("/boom")
        void boom() {
            throw new BadSqlGrammarException(
                    "list agents",
                    "select * from agent where tenant = 'standalone'",
                    new SQLException("Table 'agent' doesn't exist"));
        }
    }
}
