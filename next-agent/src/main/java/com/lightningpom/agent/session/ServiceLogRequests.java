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

import com.lightningpom.agent.file.ServiceLogStore;
import com.lightningpom.protocol.ServiceLogAction;
import com.lightningpom.protocol.ServiceLogRequest;
import com.lightningpom.protocol.ServiceLogResult;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.function.BooleanSupplier;

/**
 * One log request's answer and the output pumps behind it. A tail reads the newest lines; a clear removes the
 * files, closes the open sink first - Windows refuses to delete a file a process holds - and reopens it so a
 * running service keeps logging.
 */
final class ServiceLogRequests {

    private final ServiceLogStore logs;
    private final ServiceReports reports;
    private final Map<String, ManagedService> services;
    private final BooleanSupplier closing;

    ServiceLogRequests(
            ServiceLogStore logs,
            ServiceReports reports,
            Map<String, ManagedService> services,
            BooleanSupplier closing) {
        this.logs = logs;
        this.reports = reports;
        this.services = services;
        this.closing = closing;
    }

    /**
     * A refusal (an unreadable directory, a bad id) crosses the wire as an accepted=false result rather than as a
     * dropped frame, because the operator asked and deserves an answer.
     */
    void request(ServiceLogRequest frame) {
        if (closing.getAsBoolean()) {
            return;
        }
        try {
            if (frame.action() == ServiceLogAction.CLEAR) {
                int cleared = 0;
                ManagedService managed;
                synchronized (services) {
                    managed = services.get(frame.serviceId());
                }
                if (managed == null) {
                    cleared = logs.clear(frame.serviceId());
                } else {
                    synchronized (managed) {
                        boolean wasOpen = managed.sink != null;
                        closeSink(managed);
                        cleared = logs.clear(frame.serviceId());
                        if (wasOpen) {
                            openSink(logs, managed);
                        }
                    }
                }
                reports.log(new ServiceLogResult(
                        frame.requestId(), frame.serviceId(), frame.action(), true, null, false, 0, cleared, null));
            } else {
                ServiceLogStore.Tail tail = logs.tail(frame.serviceId(), frame.tailLines());
                reports.log(new ServiceLogResult(
                        frame.requestId(),
                        frame.serviceId(),
                        frame.action(),
                        true,
                        tail.text(),
                        tail.truncated(),
                        tail.lines(),
                        0,
                        null));
            }
        } catch (RuntimeException refused) {
            reports.log(new ServiceLogResult(
                    frame.requestId(),
                    frame.serviceId(),
                    frame.action(),
                    false,
                    null,
                    false,
                    0,
                    0,
                    ServiceReports.reason(refused)));
        }
    }

    /**
     * Both streams feed the managed service's current sink, whose writes are serialized; EOF ends one pump, not
     * the service. The sink is read per chunk rather than captured, because a clear swaps it under a running
     * process and the output after the clear belongs in the new file.
     */
    static void pump(ExecutorService commands, InputStream stream, ManagedService managed) {
        commands.execute(() -> {
            byte[] buffer = new byte[8 * 1024];
            try (stream) {
                int read;
                while ((read = stream.read(buffer)) >= 0) {
                    ServiceLogStore.Sink sink = managed.sink;
                    if (sink != null) {
                        sink.write(buffer, 0, read);
                    }
                }
            } catch (IOException | RuntimeException bestEffortFailure) {
                // A stream that fails or a sink that is closed at shutdown is not a reason to stop the service.

                System.getLogger(AgentServiceWorker.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            }
        });
    }

    /** Opens the definition's sink, called only when the service has none. */
    static void openSink(ServiceLogStore logs, ManagedService managed) {
        managed.sink = logs.open(
                managed.definition.serviceId(), managed.definition.logMaxBytes(), managed.definition.logKeepFiles());
    }

    static void closeSink(ManagedService managed) {
        if (managed.sink != null) {
            try {
                managed.sink.close();
            } catch (RuntimeException bestEffortFailure) {
                // swallow: a sink that cannot close loses its tail, not the service.

                System.getLogger(AgentServiceWorker.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            }
            managed.sink = null;
        }
    }
}
