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
package com.lightningpom.pipeline.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.lightningpom.asset.controlplane.controller.AgentExceptionHandler;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.platform.controlplane.controller.CommandExceptionHandler;
import com.lightningpom.platform.controlplane.error.ErrorView;
import com.lightningpom.protocol.ErrorCode;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * The boundary's refusals are the only trace an operator has when an agent misbehaves between two
 * audits, so the level carries the decision: a refusal that maps onto a 5xx means the machine in
 * front of the platform is in trouble and must be greppable at warn, while a refusal the caller can
 * fix is answered completely enough that info is its honest ceiling. Built by hand outside any
 * request, the advice says "an unbound context" rather than inventing a route.
 */
class ApiExceptionHandlerLogTest {

    private final ListAppender<ILoggingEvent> capture = new ListAppender<>();
    private final Logger logger =
            (Logger) LoggerFactory.getLogger("com.lightningpom.platform.controlplane.controller.AdviceSupport");
    private final Logger agentLogger = (Logger) LoggerFactory.getLogger(AgentExceptionHandler.class);

    @BeforeEach
    void attachCapture() {
        capture.start();
        logger.addAppender(capture);
        agentLogger.addAppender(capture);
    }

    @AfterEach
    void detachCapture() {
        logger.detachAppender(capture);
        agentLogger.detachAppender(capture);
        capture.stop();
    }

    @Test
    void aRefusalThatMeansMachineTroubleLogsAsAWarning() {
        ResponseEntity<ErrorView> answer = new CommandExceptionHandler()
                .refused(new FileTransferRejectedException(ErrorCode.INTERNAL, "disk died on the agent"));

        assertEquals(HttpStatus.BAD_GATEWAY, answer.getStatusCode(), "sanity: the mapping did not move");
        ILoggingEvent event = eventWith("transfer refusal INTERNAL");
        assertEquals(Level.WARN, event.getLevel(), "a machine in trouble is a warning, not a footnote");
        assertTrue(event.getFormattedMessage().contains("502"), event.getFormattedMessage());
        assertTrue(event.getFormattedMessage().contains("an unbound context"), event.getFormattedMessage());
    }

    @Test
    void aRefusalTheCallerCanFixLogsBelowWarning() {
        new CommandExceptionHandler()
                .refused(new FileTransferRejectedException(ErrorCode.CONFLICT, "the transfer already ended"));

        ILoggingEvent event = eventWith("transfer refusal CONFLICT");
        assertTrue(
                event.getLevel().toInt() < Level.WARN_INT,
                "a refusal the caller can fix is not a warning: " + event.getLevel());
        assertTrue(event.getFormattedMessage().contains("409"), event.getFormattedMessage());
    }

    @Test
    void anAgentThatDoesNotAnswerLogsTheGapItLeft() {
        new AgentExceptionHandler().unreachable();

        ILoggingEvent event = eventWith("answering 503");
        assertEquals(Level.WARN, event.getLevel(), event.getFormattedMessage());
        assertTrue(event.getFormattedMessage().contains("an unbound context"), event.getFormattedMessage());
    }

    private ILoggingEvent eventWith(String fragment) {
        List<ILoggingEvent> lines = capture.list.stream()
                .filter(event -> event.getFormattedMessage().contains(fragment))
                .toList();
        return lines.stream()
                .findFirst()
                .orElseThrow(() -> new AssertionError("no log line carried \"" + fragment + "\"; got "
                        + capture.list.stream()
                                .map(ILoggingEvent::getFormattedMessage)
                                .toList()));
    }
}
