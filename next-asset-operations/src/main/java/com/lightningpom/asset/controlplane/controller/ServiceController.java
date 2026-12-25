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

import com.lightningpom.asset.core.usecase.ClearServiceLogsUseCase;
import com.lightningpom.asset.core.usecase.CreateServiceUseCase;
import com.lightningpom.asset.core.usecase.DeleteServiceUseCase;
import com.lightningpom.asset.core.usecase.GetServiceUseCase;
import com.lightningpom.asset.core.usecase.ListServicesUseCase;
import com.lightningpom.asset.core.usecase.ReadServiceLogsUseCase;
import com.lightningpom.asset.core.usecase.ReadServiceRuntimeUseCase;
import com.lightningpom.asset.core.usecase.RestartServiceUseCase;
import com.lightningpom.asset.core.usecase.StartServiceUseCase;
import com.lightningpom.asset.core.usecase.StopServiceUseCase;
import com.lightningpom.asset.core.usecase.UpdateServiceUseCase;
import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.service.ServiceLogTail;
import com.lightningpom.protocol.ServiceLogRequest;
import java.time.Clock;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The constant services a tenant owns.
 *
 * <p>Eight routes: the rows and their five writes, plus the three process actions. The runtime mirror is folded
 * into the read views rather than given a route of its own - it is evidence about the same service, and an
 * operator reading a row wants "what is it doing" beside "what is it", not a second request.
 *
 * <p>A definition write is offline-tolerant by design: the row is the truth and an agent that is not connected
 * gets it on the next reconcile. The actions are not - start, stop and restart need a live machine, which is why
 * they surface {@code AGENT_UNREACHABLE} rather than recording an intent nobody carries out.
 */
@RestController
@RequestMapping("/api/v1/services")
public class ServiceController {

    private final CreateServiceUseCase create;
    private final ListServicesUseCase list;
    private final GetServiceUseCase get;
    private final ReadServiceRuntimeUseCase readRuntime;
    private final UpdateServiceUseCase update;
    private final DeleteServiceUseCase delete;
    private final StartServiceUseCase start;
    private final StopServiceUseCase stop;
    private final RestartServiceUseCase restart;
    private final ReadServiceLogsUseCase readLogs;
    private final ClearServiceLogsUseCase clearLogs;

    private final Clock clock;

    public ServiceController(
            CreateServiceUseCase create,
            ListServicesUseCase list,
            GetServiceUseCase get,
            ReadServiceRuntimeUseCase readRuntime,
            UpdateServiceUseCase update,
            DeleteServiceUseCase delete,
            StartServiceUseCase start,
            StopServiceUseCase stop,
            RestartServiceUseCase restart,
            ReadServiceLogsUseCase readLogs,
            ClearServiceLogsUseCase clearLogs,
            Clock clock) {
        this.create = create;
        this.list = list;
        this.get = get;
        this.readRuntime = readRuntime;
        this.update = update;
        this.delete = delete;
        this.start = start;
        this.stop = stop;
        this.restart = restart;
        this.readLogs = readLogs;
        this.clearLogs = clearLogs;
        this.clock = clock;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ConstantServiceView create(@AuthenticationPrincipal Principal caller, @RequestBody ServiceBody body) {
        return ServiceApiSupport.view(
                readRuntime,
                caller,
                create.create(caller, caller.tenant(), ServiceApiSupport.draft(body), clock.instant()));
    }

    @GetMapping
    public PageResult<ConstantServiceView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return list.page(caller, caller.tenant(), PageRequest.of(current, size))
                .map(definition -> ServiceApiSupport.view(readRuntime, caller, definition));
    }

    @GetMapping("/{id}")
    public ConstantServiceView find(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        return ServiceApiSupport.view(readRuntime, caller, get.get(caller, caller.tenant(), Uuids.service(id)));
    }

    @PutMapping("/{id}")
    public ConstantServiceView update(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody ServiceBody body) {
        return ServiceApiSupport.view(
                readRuntime,
                caller,
                update.update(
                        caller, caller.tenant(), Uuids.service(id), ServiceApiSupport.draft(body), clock.instant()));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestParam(name = "confirmName") String confirmName) {
        delete.delete(caller, caller.tenant(), Uuids.service(id), confirmName, clock.instant());
    }

    @PostMapping("/{id}/start")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void start(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        start.start(caller, caller.tenant(), Uuids.service(id), clock.instant());
    }

    @PostMapping("/{id}/stop")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void stop(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        stop.stop(caller, caller.tenant(), Uuids.service(id), clock.instant());
    }

    @PostMapping("/{id}/restart")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void restart(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        restart.restart(caller, caller.tenant(), Uuids.service(id), clock.instant());
    }

    /** The newest lines of one service's output; {@code tail} defaults to 200 and is bounded by the frame. */
    @GetMapping("/{id}/logs")
    public ServiceLogView logs(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestParam(name = "tail", required = false) Integer tail) {
        UUID serviceId = Uuids.service(id);
        ServiceLogTail answer = readLogs.read(
                caller, caller.tenant(), serviceId, tail == null ? ServiceLogRequest.DEFAULT_TAIL_LINES : tail);
        return new ServiceLogView(serviceId, answer.text(), answer.truncated(), answer.lines());
    }

    /**
     * Clears one service's output. The name has to be echoed back, the same confirm the definition delete asks
     * for: wiping the only evidence of why a process failed is a destructive act, not a toggle.
     */
    @DeleteMapping("/{id}/logs")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clearLogs(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestParam(name = "confirmName") String confirmName) {
        clearLogs.clear(caller, caller.tenant(), Uuids.service(id), confirmName, clock.instant());
    }
}
