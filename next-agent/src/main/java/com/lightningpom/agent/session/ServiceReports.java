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

import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ServiceActionResult;
import com.lightningpom.protocol.ServiceDefinitionAck;
import com.lightningpom.protocol.ServiceDefinitionFrame;
import com.lightningpom.protocol.ServiceDesiredStateFrame;
import com.lightningpom.protocol.ServiceLogResult;
import com.lightningpom.protocol.ServiceRuntimeReport;
import java.time.Instant;
import java.util.ArrayList;

/**
 * The frames a service's state changes travel in: one runtime report per transition, one ack per definition,
 * one result per action, one log answer per request. Every send is best-effort - the next report carries the
 * state - so a session that is already gone cannot turn into a supervisor failure.
 */
final class ServiceReports {

    private final AgentFrameSender sender;

    ServiceReports(AgentFrameSender sender) {
        this.sender = sender;
    }

    void report(ManagedService managed) {
        var definition = managed.definition;
        try {
            sender.send(
                    MsgType.SERVICE_RUNTIME,
                    new ServiceRuntimeReport(
                            definition.serviceId(),
                            definition.agentId(),
                            managed.desired,
                            managed.actual,
                            managed.pid(),
                            managed.exitCode,
                            managed.restartCount,
                            new ArrayList<>(managed.crashes),
                            managed.lastError,
                            Instant.now().toEpochMilli(),
                            definition.version(),
                            managed.health,
                            managed.probeError));
        } catch (RuntimeException bestEffortFailure) {
            // swallow: a report that cannot be sent is not a reason to stop the process; the next report carries the
            // state.

            System.getLogger(AgentServiceWorker.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    void ack(ServiceDefinitionFrame frame, boolean accepted, String reason) {
        try {
            sender.send(
                    MsgType.SERVICE_DEFINITION_ACK,
                    new ServiceDefinitionAck(frame.requestId(), frame.serviceId(), frame.version(), accepted, reason));
        } catch (RuntimeException bestEffortFailure) {
            // swallow: session gone - there is nothing left to report to.

            System.getLogger(AgentServiceWorker.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    void result(ServiceDesiredStateFrame frame, boolean accepted, Long pid, String reason) {
        try {
            sender.send(
                    MsgType.SERVICE_ACTION_RESULT,
                    new ServiceActionResult(frame.requestId(), frame.serviceId(), accepted, pid, reason));
        } catch (RuntimeException bestEffortFailure) {
            // swallow: session gone - there is nothing left to report to.

            System.getLogger(AgentServiceWorker.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    void log(ServiceLogResult result) {
        try {
            sender.send(MsgType.SERVICE_LOG_RESULT, result);
        } catch (RuntimeException bestEffortFailure) {
            // swallow: session gone - there is nothing left to report to.

            System.getLogger(AgentServiceWorker.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    static String reason(Throwable failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) {
            message = failure.getClass().getSimpleName();
        }
        return message.length() <= 512 ? message : message.substring(0, 512);
    }
}
