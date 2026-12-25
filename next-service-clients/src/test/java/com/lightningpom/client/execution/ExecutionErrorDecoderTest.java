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
package com.lightningpom.client.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.port.AgentPolicyUnsupportedException;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandAbortRefusedException;
import com.lightningpom.core.port.CommandRefusedException;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.CommandTimedOutException;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.service.ServiceRejectedException;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.ErrorCode;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** The refusal vocabulary decoded from the gateway's internal execution doors stays stable across services. */
class ExecutionErrorDecoderTest {

    private static RestClientResponseException response(int status, String body) {
        return new RestClientResponseException(
                "refused",
                status,
                body,
                HttpHeaders.EMPTY,
                body.getBytes(StandardCharsets.UTF_8),
                StandardCharsets.UTF_8);
    }

    private static String body(String code, String message, String field) {
        return "{\"code\":\"" + code + "\",\"message\":\"" + message + "\",\"field\":\"" + field + "\"}";
    }

    @Test
    void dockerDecodesEveryPortStatus() {
        assertInstanceOf(
                IllegalArgumentException.class,
                ExecutionErrorDecoder.dockerStatus("pull", 400, body("BAD", "bad", "")));
        assertInstanceOf(AgentNotFoundException.class, ExecutionErrorDecoder.dockerStatus("pull", 404, ""));
        assertInstanceOf(AgentUnreachableException.class, ExecutionErrorDecoder.dockerStatus("pull", 503, ""));
        assertInstanceOf(
                AgentPolicyUnsupportedException.class,
                ExecutionErrorDecoder.dockerStatus("pull", 422, body("UNSUPPORTED", "no capability", "")));

        DockerRejectedException refused = assertInstanceOf(
                DockerRejectedException.class,
                ExecutionErrorDecoder.dockerStatus("pull", 409, body("TIMED_OUT", "busy", "")));
        assertEquals(DockerRejectedException.Reason.TIMED_OUT, refused.reason());

        // An unknown code and an unreadable body both fall back rather than masking the refusal status.
        DockerRejectedException unknown = assertInstanceOf(
                DockerRejectedException.class,
                ExecutionErrorDecoder.dockerStatus("pull", 409, body("SOMETHING_NEW", "busy", "")));
        assertEquals(DockerRejectedException.Reason.FAILED, unknown.reason());
        assertInstanceOf(DockerRejectedException.class, ExecutionErrorDecoder.dockerStatus("pull", 409, "not json"));
        assertTrue(
                ExecutionErrorDecoder.dockerStatus("pull", 500, "").getMessage().contains("with 500"));
    }

    @Test
    void transportFailureIsReportedAsUnreachable() {
        IllegalStateException failure = assertInstanceOf(
                IllegalStateException.class, ExecutionErrorDecoder.docker("pull", new RestClientException("down")));
        assertTrue(failure.getMessage().contains("could not be reached"));
    }

    @Test
    void commandAbortDecodesRefusalCodes() {
        assertInstanceOf(
                CommandAbortRefusedException.class,
                ExecutionErrorDecoder.commandAbort("abort", response(409, body("INTERNAL", "busy", ""))));
        assertInstanceOf(
                IllegalArgumentException.class, ExecutionErrorDecoder.commandAbort("abort", response(400, "")));
        assertInstanceOf(AgentNotFoundException.class, ExecutionErrorDecoder.commandAbort("abort", response(404, "")));
        assertInstanceOf(
                AgentUnreachableException.class, ExecutionErrorDecoder.commandAbort("abort", response(503, "")));
        assertInstanceOf(
                AgentPolicyUnsupportedException.class, ExecutionErrorDecoder.commandAbort("abort", response(422, "")));
        assertInstanceOf(IllegalStateException.class, ExecutionErrorDecoder.commandAbort("abort", response(500, "")));
        assertInstanceOf(
                IllegalStateException.class,
                ExecutionErrorDecoder.commandAbort("abort", new RestClientException("offline")));
    }

    @Test
    void commandDispatchSeparatesLostTimedOutAndRefused() {
        CommandExecutionSpec spec =
                new CommandExecutionSpec("cmd-1", java.util.List.of("echo"), null, null, 1000L, null, null, null);
        assertInstanceOf(
                CommandResultLostException.class,
                ExecutionErrorDecoder.commandDispatch(
                        "dispatch", spec, response(409, body("COMMAND_RESULT_LOST", "lost", ""))));
        assertInstanceOf(
                CommandTimedOutException.class,
                ExecutionErrorDecoder.commandDispatch("dispatch", spec, response(504, "")));
        CommandRefusedException refused = assertInstanceOf(
                CommandRefusedException.class,
                ExecutionErrorDecoder.commandDispatch(
                        "dispatch", spec, response(409, body("DENIED", "no permission", "roles"))));
        assertTrue(refused.getMessage().contains("cmd-1"));
        assertEquals("DENIED", refused.code());
        assertEquals("roles", refused.field());
        assertInstanceOf(
                IllegalArgumentException.class,
                ExecutionErrorDecoder.commandDispatch("dispatch", spec, response(400, "")));
        assertInstanceOf(
                AgentNotFoundException.class,
                ExecutionErrorDecoder.commandDispatch("dispatch", spec, response(404, "")));
        assertInstanceOf(
                AgentUnreachableException.class,
                ExecutionErrorDecoder.commandDispatch("dispatch", spec, response(503, "")));
        assertInstanceOf(
                AgentPolicyUnsupportedException.class,
                ExecutionErrorDecoder.commandDispatch("dispatch", spec, response(422, "")));
        assertInstanceOf(
                IllegalStateException.class,
                ExecutionErrorDecoder.commandDispatch("dispatch", spec, response(500, "")));
        assertInstanceOf(
                IllegalStateException.class,
                ExecutionErrorDecoder.commandDispatch("dispatch", spec, new RestClientException("offline")));
    }

    @Test
    void serviceFileAndUpgradeDecodeTheirOwnVocabularies() {
        assertInstanceOf(ServiceRejectedException.class, ExecutionErrorDecoder.service("save", response(409, "")));
        assertInstanceOf(IllegalArgumentException.class, ExecutionErrorDecoder.service("save", response(400, "")));
        assertInstanceOf(AgentNotFoundException.class, ExecutionErrorDecoder.service("save", response(404, "")));
        assertInstanceOf(AgentUnreachableException.class, ExecutionErrorDecoder.service("save", response(503, "")));
        assertInstanceOf(
                AgentPolicyUnsupportedException.class, ExecutionErrorDecoder.service("save", response(422, "")));
        assertInstanceOf(IllegalStateException.class, ExecutionErrorDecoder.service("save", response(500, "")));
        assertInstanceOf(
                IllegalStateException.class, ExecutionErrorDecoder.service("save", new RestClientException("offline")));

        FileTransferRejectedException fileRefusal = assertInstanceOf(
                FileTransferRejectedException.class,
                ExecutionErrorDecoder.file("write", response(409, body("INTERNAL", "denied", ""))));
        assertEquals(ErrorCode.INTERNAL, fileRefusal.code());
        assertInstanceOf(IllegalArgumentException.class, ExecutionErrorDecoder.file("write", response(400, "")));
        assertInstanceOf(AgentNotFoundException.class, ExecutionErrorDecoder.file("write", response(404, "")));
        assertInstanceOf(AgentUnreachableException.class, ExecutionErrorDecoder.file("write", response(503, "")));
        assertInstanceOf(AgentPolicyUnsupportedException.class, ExecutionErrorDecoder.file("write", response(422, "")));
        assertInstanceOf(IllegalStateException.class, ExecutionErrorDecoder.file("write", response(500, "")));
        assertInstanceOf(
                IllegalStateException.class, ExecutionErrorDecoder.file("write", new RestClientException("offline")));

        assertInstanceOf(IllegalStateException.class, ExecutionErrorDecoder.upgrade("install", response(409, "")));
        assertInstanceOf(IllegalArgumentException.class, ExecutionErrorDecoder.upgrade("install", response(400, "")));
        assertInstanceOf(AgentNotFoundException.class, ExecutionErrorDecoder.upgrade("install", response(404, "")));
        assertInstanceOf(AgentUnreachableException.class, ExecutionErrorDecoder.upgrade("install", response(503, "")));
        assertInstanceOf(
                AgentPolicyUnsupportedException.class, ExecutionErrorDecoder.upgrade("install", response(422, "")));
        assertInstanceOf(IllegalStateException.class, ExecutionErrorDecoder.upgrade("install", response(500, "")));
        assertInstanceOf(
                IllegalStateException.class,
                ExecutionErrorDecoder.upgrade("install", new RestClientException("offline")));
    }
}
