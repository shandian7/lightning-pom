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

import com.lightningpom.asset.controlplane.application.CommandBatchService;
import com.lightningpom.asset.core.command.CommandBatchView;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** One script template fanned out to a bounded set of machines; each target keeps its own run row. */
@RestController
@RequestMapping(path = "/api/v1/command-batches")
public class CommandBatchController {

    private final CommandBatchService batches;
    private final Clock clock;

    public CommandBatchController(CommandBatchService batches, Clock clock) {
        this.batches = batches;
        this.clock = clock;
    }

    @PostMapping
    public ResponseEntity<CommandBatchAccepted> create(
            @AuthenticationPrincipal Principal caller, @RequestBody BatchRequest body) {
        CommandBatchView batch = batches.create(
                caller,
                body.scriptId(),
                body.agentIds(),
                body.timeoutMillis(),
                body.concurrency(),
                body.variables(),
                body.secretRefs(),
                clock.instant());
        return ResponseEntity.accepted()
                .body(new CommandBatchAccepted(batch.id().toString()));
    }

    @GetMapping
    public PageResult<CommandBatchView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return batches.list(caller, PageRequest.of(current, size));
    }

    @GetMapping(path = "/{id}")
    public CommandBatchView view(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        return batches.view(caller, id);
    }

    @PostMapping(path = "/{id}/cancel")
    public ResponseEntity<CommandBatchView> cancel(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        return ResponseEntity.accepted().body(batches.cancel(caller, id, clock.instant()));
    }

    /**
     * One batch request. {@code secretRefs} maps a placeholder to an asset id, never to a credential: the
     * dispatcher opens the asset through the same path a single run uses, so no plaintext is stored here.
     */
    public record BatchRequest(
            UUID scriptId,
            List<String> agentIds,
            Long timeoutMillis,
            Integer concurrency,
            Map<String, String> variables,
            Map<String, String> secretRefs) {}

    public record CommandBatchAccepted(String id) {}
}
