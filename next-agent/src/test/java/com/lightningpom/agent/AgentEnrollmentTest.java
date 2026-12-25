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
package com.lightningpom.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * The two answers an enrolling agent gives a human: which URL it decided to call, and what it makes of not
 * getting through.
 *
 * <p>The second one is here because of a measured defect rather than a hypothetical one. Running the shipped
 * jar against a port nothing listened on printed "cannot reach the control plane to enroll: null" — the HTTP
 * client reports a refused connection as an {@code IOException} with no message of its own, and the log line
 * printed exactly that. An operator staring at "null" cannot tell an outage from a typo in {@code --server}.
 */
class AgentEnrollmentTest {

    @Test
    void theHttpEndpointIsDerivedFromTheWebSocketUrlTheOperatorGave() {
        assertEquals(
                URI.create("http://127.0.0.1:8080/api/v1/agent/enrollment"),
                AgentEnrollment.enrollmentUri(URI.create("ws://127.0.0.1:8080/api/v1/agent/session")));
        assertEquals(
                URI.create("https://control.example/api/v1/agent/enrollment"),
                AgentEnrollment.enrollmentUri(URI.create("wss://control.example/api/v1/agent/session")));
    }

    /**
     * One 503 used to be fatal: every status except 201/401 returned false, and the daemon exited.
     * A server-side or throttled answer is transient, so it has to come back around the retry loop;
     * a refused code is the configuration fact that no retry will change.
     */
    @Test
    void transientAnswersAreRetriedButARefusedCodeIsFinal() {
        assertEquals(AgentEnrollment.Outcome.READY, AgentEnrollment.classify(201));
        for (int status : new int[] {429, 500, 502, 503, 504}) {
            assertEquals(
                    AgentEnrollment.Outcome.RETRY,
                    AgentEnrollment.classify(status),
                    "HTTP " + status + " is not a reason to stop the process");
        }
        assertEquals(AgentEnrollment.Outcome.RECONCILE, AgentEnrollment.classify(401));
        assertEquals(AgentEnrollment.Outcome.FATAL, AgentEnrollment.classify(400));
        assertEquals(AgentEnrollment.Outcome.FATAL, AgentEnrollment.classify(403));
    }

    @Test
    void aControlPlaneBehindAPathPrefixKeepsThatPrefix() {
        assertEquals(
                URI.create("http://host:8080/gateway/api/v1/agent/enrollment"),
                AgentEnrollment.enrollmentUri(URI.create("ws://host:8080/gateway/api/v1/agent/session")));
    }

    @Test
    void aFailureWithItsOwnWordsIsReportedInThem() {
        assertEquals("too many redirects", AgentEnrollment.describe(new IOException("too many redirects")));
        assertEquals(
                "timed out",
                AgentEnrollment.describe(new IOException(" ", new IOException("timed out"))),
                "a blank message is not a message; the next thing that speaks wins");
    }

    @Test
    void aFailureWithNoWordsOfItsOwnBorrowsItsCause() {
        IOException bare = new IOException(null, new ConnectException("Connection refused"));
        String described = AgentEnrollment.describe(bare);
        assertEquals("Connection refused", described);
        assertFalse(described.contains("null"), "never print a null where a reason belongs: " + described);

        assertEquals(
                "java.io.IOException",
                AgentEnrollment.describe(new IOException((String) null)),
                "and when there is truly nothing to say, say at least which failure this was");
    }

    /**
     * The shape above is a guess about the JDK until a real refused connection says otherwise, so this asks
     * the client itself. Port 1 on loopback answers with whatever the platform gives, and the assertion is on
     * the sentence the operator would see, not on the exception class the platform happens to choose.
     */
    @Test
    void aRefusedConnectionIsDescribedAsSomethingAnOperatorCanActOn() {
        HttpClient client =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:1/api/v1/agent/enrollment"))
                .timeout(Duration.ofSeconds(5))
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build();

        IOException thrown = assertIoUnreachable(client, request);
        String described = AgentEnrollment.describe(thrown);

        assertFalse(described.isBlank(), "an empty description is the bug that shipped: " + described);
        assertFalse(
                "null".equals(described), "the shipped jar printed exactly this; measured on 2026-11-03: " + described);
        assertTrue(
                described.length() > 3,
                "shorter than this tells an operator nothing they can search for: " + described);
    }

    private static IOException assertIoUnreachable(HttpClient client, HttpRequest request) {
        try {
            HttpResponse<String> answered = client.send(request, HttpResponse.BodyHandlers.ofString());
            throw new AssertionError("port 1 answered with HTTP " + answered.statusCode()
                    + "; this test needs a port nothing listens on");
        } catch (IOException unreachable) {
            return unreachable;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while probing a dead port", interrupted);
        }
    }
}
