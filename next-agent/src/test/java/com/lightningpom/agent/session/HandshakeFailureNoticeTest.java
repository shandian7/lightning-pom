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
package com.lightningpom.agent.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.ConnectException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The retry loop has no final exception to read, so these assertions are the only thing standing between
 * a silent agent and an operator who can see which address is wrong. Every case is a count and a duration:
 * no clock, no socket, no sleeping.
 */
class HandshakeFailureNoticeTest {

    private static final URI TARGET = URI.create("wss://cp.example:18443/api/v1/agent/session");
    private static final RuntimeException CAUSE = new IllegalStateException("agent session was not acknowledged");

    private final List<String> warnings = new ArrayList<>();
    private final List<String> recoveries = new ArrayList<>();

    private HandshakeFailureNotice notice(Duration window) {
        return new HandshakeFailureNotice(TARGET, window, warnings::add, recoveries::add);
    }

    @Test
    void theFirstTwoFailuresStayQuietAndTheThirdNamesTheEndpointAndTheCause() {
        HandshakeFailureNotice notice = notice(Duration.ofSeconds(60));

        notice.failed(CAUSE, Duration.ofSeconds(1));
        notice.failed(CAUSE, Duration.ofSeconds(2));
        assertTrue(warnings.isEmpty(), "a transient blip is not a control plane outage: " + warnings);

        notice.failed(CAUSE, Duration.ofSeconds(4));
        assertEquals(1, warnings.size());
        String first = warnings.get(0);
        assertTrue(
                first.contains(TARGET.toString()),
                "the URL is the only part of a refused connection an" + " operator can act on: " + first);
        assertTrue(first.contains("3 failed attempts"), first);
        assertTrue(first.contains("IllegalStateException"), first);
        assertTrue(first.contains("agent session was not acknowledged"), first);
    }

    @Test
    void aChainWithNullMessagesStillNamesTheEndpointAndTheExceptionTypes() {
        HandshakeFailureNotice notice = notice(Duration.ofSeconds(60));
        RuntimeException quiet = new RuntimeException(new ConnectException());

        for (int i = 0; i < HandshakeFailureNotice.FIRST_REPORT_AFTER; i++) {
            notice.failed(quiet, Duration.ofSeconds(1));
        }

        assertTrue(warnings.get(0).contains(TARGET.toString()), warnings.get(0));
        assertTrue(warnings.get(0).contains("ConnectException"), warnings.get(0));
    }

    @Test
    void steadyStateReportsAtMostOncePerBackoffWindow() {
        HandshakeFailureNotice notice = notice(Duration.ofSeconds(3));

        for (int i = 0; i < 3; i++) {
            notice.failed(CAUSE, Duration.ofSeconds(1));
        }
        assertEquals(1, warnings.size());

        notice.failed(CAUSE, Duration.ofSeconds(1));
        notice.failed(CAUSE, Duration.ofSeconds(1));
        assertEquals(1, warnings.size(), "two short waits inside the window must not produce a second line");

        notice.failed(CAUSE, Duration.ofSeconds(1));
        assertEquals(2, warnings.size(), "crossing the window produces exactly one summary");
    }

    @Test
    void aRecoveredSessionSaysSoOnceAndStartsTheNextRunClean() {
        HandshakeFailureNotice notice = notice(Duration.ofSeconds(60));

        for (int i = 0; i < 3; i++) {
            notice.failed(CAUSE, Duration.ofSeconds(1));
        }
        notice.succeeded();

        assertEquals(1, recoveries.size());
        assertTrue(recoveries.get(0).contains(TARGET.toString()), recoveries.get(0));
        assertTrue(recoveries.get(0).contains("3 failed attempts"), recoveries.get(0));

        notice.failed(CAUSE, Duration.ofSeconds(1));
        notice.failed(CAUSE, Duration.ofSeconds(1));
        assertEquals(1, warnings.size(), "the counter restarted, so two failures are quiet again");
    }
}
