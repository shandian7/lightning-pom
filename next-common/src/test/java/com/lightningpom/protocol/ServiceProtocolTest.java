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
package com.lightningpom.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ServiceProtocolTest {

    private static final String SERVICE = UUID.randomUUID().toString();
    private static final String AGENT = UUID.randomUUID().toString();

    @Test
    void aFileDefinitionCarriesItsCommandAndVersion() {
        ServiceDefinitionPayload definition = new ServiceDefinitionPayload(
                SERVICE,
                AGENT,
                "worker",
                ServiceRunMode.FILE,
                null,
                null,
                null,
                "sleep 60",
                null,
                "/tmp",
                Map.of("TOKEN", "secret-value"),
                ServiceRestartPolicy.ON_FAILURE,
                false,
                10L * 1024 * 1024,
                5,
                7);
        ServiceDefinitionFrame frame = new ServiceDefinitionFrame("r1", SERVICE, 7, false, definition);

        assertEquals("worker", definition.name());
        assertEquals(7, frame.version());
        assertFalse(
                definition.toString().contains("secret-value"),
                "the environment is redacted from a printed definition");
        assertFalse(frame.toString().contains("secret-value"));
    }

    @Test
    void theModesRequireTheirOwnLaunchFields() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ServiceDefinitionPayload(
                        SERVICE,
                        AGENT,
                        "x",
                        ServiceRunMode.JAR,
                        null,
                        null,
                        null,
                        "true",
                        null,
                        "/tmp",
                        Map.of(),
                        ServiceRestartPolicy.NEVER,
                        false,
                        1024,
                        1,
                        1));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ServiceDefinitionPayload(
                        SERVICE,
                        AGENT,
                        "x",
                        ServiceRunMode.FILE,
                        null,
                        null,
                        null,
                        null,
                        null,
                        "/tmp",
                        Map.of(),
                        ServiceRestartPolicy.NEVER,
                        false,
                        1024,
                        1,
                        1));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ServiceDefinitionPayload(
                        SERVICE,
                        AGENT,
                        "x",
                        ServiceRunMode.SCRIPT,
                        null,
                        null,
                        null,
                        null,
                        "not-a-uuid",
                        "/tmp",
                        Map.of(),
                        ServiceRestartPolicy.NEVER,
                        false,
                        1024,
                        1,
                        1));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ServiceDefinitionPayload(
                        SERVICE,
                        AGENT,
                        "x",
                        ServiceRunMode.SCRIPT,
                        null,
                        null,
                        null,
                        null,
                        SERVICE,
                        "/tmp",
                        Map.of(),
                        ServiceRestartPolicy.NEVER,
                        false,
                        1024,
                        1,
                        1));
    }

    @Test
    void aScriptDefinitionCarriesItsRenderedBodyAndProvenance() {
        ServiceDefinitionPayload definition = new ServiceDefinitionPayload(
                SERVICE,
                AGENT,
                "nightly",
                ServiceRunMode.SCRIPT,
                null,
                null,
                null,
                "echo one\necho two\n",
                SERVICE,
                "/tmp",
                Map.of(),
                ServiceRestartPolicy.ON_FAILURE,
                false,
                1024,
                1,
                3);
        assertEquals(ServiceRunMode.SCRIPT, definition.runMode());
        assertEquals(SERVICE, definition.scriptId());
        assertEquals("echo one\necho two\n", definition.command());
    }

    @Test
    void aCommandMayBeManyLinesButNeverANul() {
        ServiceDefinitionPayload definition = new ServiceDefinitionPayload(
                SERVICE,
                AGENT,
                "x",
                ServiceRunMode.FILE,
                null,
                null,
                null,
                "line one\nline two\ttabbed",
                null,
                "/tmp",
                Map.of(),
                ServiceRestartPolicy.NEVER,
                false,
                1024,
                1,
                1);
        assertEquals("line one\nline two\ttabbed", definition.command());
        assertThrows(
                IllegalArgumentException.class,
                () -> new ServiceDefinitionPayload(
                        SERVICE,
                        AGENT,
                        "x",
                        ServiceRunMode.FILE,
                        null,
                        null,
                        null,
                        "bad\0command",
                        null,
                        "/tmp",
                        Map.of(),
                        ServiceRestartPolicy.NEVER,
                        false,
                        1024,
                        1,
                        1));
    }

    @Test
    void theDefinitionFramesRefuseHalfShapesAndStaleAcks() {
        ServiceDefinitionPayload definition = new ServiceDefinitionPayload(
                SERVICE,
                AGENT,
                "x",
                ServiceRunMode.FILE,
                null,
                null,
                null,
                "true",
                null,
                "/tmp",
                Map.of(),
                ServiceRestartPolicy.NEVER,
                false,
                1024,
                1,
                1);
        assertThrows(
                IllegalArgumentException.class, () -> new ServiceDefinitionFrame("r1", SERVICE, 1, true, definition));
        assertThrows(IllegalArgumentException.class, () -> new ServiceDefinitionFrame("r1", SERVICE, 1, false, null));
        assertThrows(IllegalArgumentException.class, () -> new ServiceDefinitionAck("r1", SERVICE, 1, false, null));
        assertThrows(IllegalArgumentException.class, () -> new ServiceDesiredStateFrame("r1", SERVICE, null));
        assertThrows(IllegalArgumentException.class, () -> new ServiceActionResult("r1", SERVICE, true, 0L, null));
    }

    @Test
    void aRuntimeReportIsBoundedAndAscending() {
        ServiceRuntimeReport report = new ServiceRuntimeReport(
                SERVICE,
                AGENT,
                ServiceDesiredState.RUNNING,
                ServiceActualState.RUNNING,
                42L,
                null,
                0,
                List.of(),
                null,
                1_700_000_000_000L,
                1);
        assertEquals(42L, report.pid());
        assertThrows(
                IllegalArgumentException.class,
                () -> new ServiceRuntimeReport(
                        SERVICE,
                        AGENT,
                        ServiceDesiredState.RUNNING,
                        ServiceActualState.FAILED,
                        null,
                        1,
                        0,
                        List.of(2L, 1L),
                        "x",
                        1,
                        1));
    }

    @Test
    void theServiceFramesTakeSeventyThroughSeventySix() {
        assertEquals(70, MsgType.SERVICE_DEFINITION.code());
        assertEquals(71, MsgType.SERVICE_DEFINITION_ACK.code());
        assertEquals(72, MsgType.SERVICE_DESIRED_STATE.code());
        assertEquals(73, MsgType.SERVICE_ACTION_RESULT.code());
        assertEquals(74, MsgType.SERVICE_RUNTIME.code());
        assertEquals(75, MsgType.SERVICE_LOG_REQUEST.code());
        assertEquals(76, MsgType.SERVICE_LOG_RESULT.code());
        assertEquals(77, MsgType.SERVICE_SNAPSHOT.code());
        assertEquals(MsgType.SERVICE_LOG_RESULT, MsgType.fromCode(76));
        assertEquals(MsgType.SERVICE_SNAPSHOT, MsgType.fromCode(77));
        assertEquals(78, MsgType.FILE_MANAGE_REQUEST.code());
        assertEquals(79, MsgType.FILE_MANAGE_RESULT.code());
        assertEquals(80, MsgType.FILE_WRITE_REQUEST.code());
        assertEquals(81, MsgType.FILE_WRITE_RESULT.code());
        assertEquals(82, MsgType.AGENT_UPGRADE_OFFER.code());
        assertEquals(83, MsgType.AGENT_UPGRADE_OFFER_ACK.code());
        assertEquals(84, MsgType.AGENT_UPGRADE_REPORT.code());
        assertEquals(85, MsgType.AGENT_UPGRADE_APPLY.code());
        assertEquals(86, MsgType.AGENT_UPGRADE_APPLY_ACK.code());
        assertEquals(MsgType.AGENT_UPGRADE_APPLY_ACK, MsgType.fromCode(86));
        assertEquals(87, MsgType.AGENT_UPGRADE_PROGRESS.code());
        assertEquals(MsgType.AGENT_UPGRADE_PROGRESS, MsgType.fromCode(87));
        assertEquals(88, MsgType.STAGE_EXIT_ACK.code());
        assertEquals(MsgType.STAGE_EXIT_ACK, MsgType.fromCode(88));
        assertEquals(89, MsgType.STAGE_ACTIVITY.code());
        assertEquals(MsgType.STAGE_ACTIVITY, MsgType.fromCode(89));
        assertEquals(90, MsgType.STAGE_ACTIVITY_ACK.code());
        assertEquals(MsgType.STAGE_ACTIVITY_ACK, MsgType.fromCode(90));
        assertEquals(91, MsgType.COMMAND_OUTPUT.code());
        assertEquals(MsgType.COMMAND_OUTPUT, MsgType.fromCode(91));
        assertEquals(92, MsgType.COMMAND_REFUSED.code());
        assertEquals(MsgType.COMMAND_REFUSED, MsgType.fromCode(92));
        assertEquals(93, MsgType.COMMAND_DISPATCH_V2.code());
        assertEquals(MsgType.COMMAND_DISPATCH_V2, MsgType.fromCode(93));
        // 2.0 removed COMMAND_DISPATCH(6) rather than leaving a second way to name a directory; the count
        // drops with it, which is why this number is asserted rather than derived.
        assertEquals(88, MsgType.values().length);
    }

    @Test
    void aLogTailNamesItsLinesAndAClearNamesNone() {
        ServiceLogRequest tail = new ServiceLogRequest("r1", SERVICE, ServiceLogAction.TAIL, 200);
        assertEquals(200, tail.tailLines());
        ServiceLogRequest clear = new ServiceLogRequest("r2", SERVICE, ServiceLogAction.CLEAR, 0);
        assertEquals(ServiceLogAction.CLEAR, clear.action());

        assertThrows(
                IllegalArgumentException.class, () -> new ServiceLogRequest("r3", SERVICE, ServiceLogAction.TAIL, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ServiceLogRequest(
                        "r4", SERVICE, ServiceLogAction.TAIL, ServiceLogRequest.MAX_TAIL_LINES + 1));
        assertThrows(
                IllegalArgumentException.class, () -> new ServiceLogRequest("r5", SERVICE, ServiceLogAction.CLEAR, 10));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ServiceLogRequest("r6", "not-a-uuid", ServiceLogAction.TAIL, 1));
    }

    @Test
    void aLogResultCarriesEitherTextOrAClearCountNeverBoth() {
        ServiceLogResult tail = new ServiceLogResult(
                "r1", SERVICE, ServiceLogAction.TAIL, true, "line one\nline two", true, 2, 0, null);
        assertEquals("line one\nline two", tail.text());
        assertFalse(tail.text().isEmpty());

        ServiceLogResult clear =
                new ServiceLogResult("r2", SERVICE, ServiceLogAction.CLEAR, true, null, false, 0, 3, null);
        assertEquals(3, clear.clearedFiles());

        ServiceLogResult refused =
                new ServiceLogResult("r3", SERVICE, ServiceLogAction.TAIL, false, null, false, 0, 0, "unreadable");
        assertEquals("unreadable", refused.reason());

        assertThrows(
                IllegalArgumentException.class,
                () -> new ServiceLogResult("r4", SERVICE, ServiceLogAction.TAIL, true, null, false, 0, 0, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ServiceLogResult("r5", SERVICE, ServiceLogAction.CLEAR, true, "text", false, 0, 0, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ServiceLogResult("r6", SERVICE, ServiceLogAction.CLEAR, false, null, false, 0, 1, "no"));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ServiceLogResult(
                        "r7",
                        SERVICE,
                        ServiceLogAction.TAIL,
                        true,
                        "x".repeat(ServiceLogResult.MAX_TEXT_CHARS + 1),
                        false,
                        1,
                        0,
                        null));
    }

    @Test
    void aNoneProbeNormalizesItsTargetAway() {
        ServiceProbe none = new ServiceProbe(ServiceProbeKind.NONE, 8080, "/health", 5, 10);
        assertEquals(0, none.port());
        assertEquals(null, none.path());
        assertEquals(30, none.intervalSeconds());
        assertEquals(3, none.failureThreshold());
        assertFalse(none.enabled());
        assertEquals(ServiceProbe.none(), none);
    }

    @Test
    void aTcpProbeNeedsAPortAndAnHttpProbeNeedsAPath() {
        assertEquals(8080, ServiceProbe.tcp(8080, 10, 2).port());
        assertEquals("/health", ServiceProbe.http(8080, "/health", 10, 2).path());
        assertThrows(IllegalArgumentException.class, () -> ServiceProbe.tcp(0, 10, 2));
        assertThrows(IllegalArgumentException.class, () -> ServiceProbe.http(8080, "health", 10, 2));
        assertThrows(IllegalArgumentException.class, () -> ServiceProbe.tcp(8080, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> ServiceProbe.tcp(8080, 10, 11));
        assertThrows(
                IllegalArgumentException.class, () -> new ServiceProbe(ServiceProbeKind.TCP, 8080, "/health", 10, 2));
    }

    @Test
    void aRuntimeReportDefaultsUnknownHealthAndKeepsAProbeError() {
        ServiceRuntimeReport report = new ServiceRuntimeReport(
                SERVICE,
                AGENT,
                ServiceDesiredState.RUNNING,
                ServiceActualState.RUNNING,
                12L,
                null,
                0,
                List.of(),
                null,
                1,
                3,
                null,
                "connect refused");
        assertEquals(ServiceHealth.UNKNOWN, report.health());
        assertEquals("connect refused", report.probeError());
        ServiceRuntimeReport unhealthy = new ServiceRuntimeReport(
                SERVICE,
                AGENT,
                ServiceDesiredState.RUNNING,
                ServiceActualState.RUNNING,
                12L,
                null,
                0,
                List.of(),
                null,
                1,
                3,
                ServiceHealth.UNHEALTHY,
                "connect refused");
        assertEquals(ServiceHealth.UNHEALTHY, unhealthy.health());
    }

    @Test
    void aSnapshotNamesBoundedServiceIds() {
        ServiceSnapshotFrame empty = new ServiceSnapshotFrame(null);
        assertEquals(List.of(), empty.serviceIds());
        assertEquals(List.of(SERVICE), new ServiceSnapshotFrame(List.of(SERVICE)).serviceIds());
        assertThrows(IllegalArgumentException.class, () -> new ServiceSnapshotFrame(List.of("not-a-uuid")));
    }
}
