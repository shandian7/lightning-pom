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

import com.lightningpom.asset.controlplane.application.DockerExecApplicationService;
import com.lightningpom.asset.controlplane.application.DockerExecApplicationService.ExecView;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.security.Principal;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The REST half of one machine's interactive exec sessions, split from {@link DockerController} so the
 * container/image routes and the long-lived process sessions stay separate routers. The endpoints, status
 * codes and response shapes are unchanged.
 */
@RestController
@RequestMapping("/api/v1/agents/{agentId}/docker")
public class DockerExecController {

    private final DockerExecApplicationService execs;

    public DockerExecController(DockerExecApplicationService execs) {
        this.execs = execs;
    }

    /**
     * Opens one interactive exec session and answers the id to poll, rather than holding the request open for the
     * process's lifetime. The open is audited once ({@code docker.exec}) after the machine accepted it; input and
     * output never reach the chain.
     *
     * <p>This is the REST half of a terminal. A WebSocket route would need the same registry and the same
     * bounds; the polling shape is what lets a browser recover from a dropped connection by asking again with
     * the last sequence it saw.
     */
    @PostMapping("/containers/{containerId}/exec")
    public ResponseEntity<ExecAccepted> startExec(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String containerId,
            @RequestBody ExecRequest body) {
        UUID execId =
                execs.start(caller, caller.tenant(), AgentId.parse(agentId), containerId, body.command(), body.user());
        return ResponseEntity.accepted().body(new ExecAccepted(execId));
    }

    /**
     * One poll of an exec session. {@code after} is the last sequence the caller already has, so a poll is
     * incremental and a dropped connection is recovered by repeating the last request rather than replaying the
     * whole transcript.
     *
     * <p>{@code exitCode} appears only after the process exited, {@code failed} only after the session failed or
     * was cancelled, and {@code running} is false once either terminal is known. A session held by another
     * tenant, agent or container answers 404 exactly like one that never existed.
     */
    @GetMapping("/containers/{containerId}/exec/{execId}")
    public ExecView viewExec(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String containerId,
            @PathVariable String execId,
            @RequestParam(defaultValue = "0") long after) {
        return execs.view(caller, caller.tenant(), AgentId.parse(agentId), containerId, execId, after);
    }

    /** Writes one already-validated text to the process's stdin. 204, because there is nothing to report. */
    @PostMapping("/containers/{containerId}/exec/{execId}/input")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void inputExec(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String containerId,
            @PathVariable String execId,
            @RequestBody ExecInputRequest body) {
        execs.input(caller, caller.tenant(), AgentId.parse(agentId), containerId, execId, body.text());
    }

    /** Closes stdin, which is an end of input rather than an end of the process. */
    @PostMapping("/containers/{containerId}/exec/{execId}/close")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void closeExecInput(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String containerId,
            @PathVariable String execId) {
        execs.closeInput(caller, caller.tenant(), AgentId.parse(agentId), containerId, execId);
    }

    /** Cancels the session: the process is stopped and its handle released. Idempotent once it ended. */
    @DeleteMapping("/containers/{containerId}/exec/{execId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelExec(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String containerId,
            @PathVariable String execId) {
        execs.cancel(caller, caller.tenant(), AgentId.parse(agentId), containerId, execId);
    }
}
