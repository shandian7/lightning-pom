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
package com.lightningpom.asset.internal;

import com.lightningpom.asset.controlplane.controller.AssetController;
import com.lightningpom.asset.controlplane.controller.ServiceController;
import com.lightningpom.asset.core.usecase.ListScriptsUseCase;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.Principal;
import com.lightningpom.platform.controlplane.security.InternalCallers;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * The asset, script and service reads the MCP tools expose on this service's behalf.
 *
 * <p>An MCP tool's answer is JSON, and the data behind it belongs to this service, so the answer is this
 * service's own JSON rather than a model of it: the tool surface stays independent of how the rows are
 * stored. The reads are therefore the very routes the console uses, and the actions are the very use cases
 * the console's buttons call.
 *
 * <p>The caller's identity travels in headers, because this service is the one that authorizes the read or
 * the write.
 */
@RestController
@RequestMapping("/internal/mcp-asset-client")
public class McpAssetClientInternalController {

    private static final TypeReference<Map<String, Object>> AS_JSON = new TypeReference<>() {};

    private final AssetController assets;
    private final ServiceController services;
    private final ListScriptsUseCase scripts;
    private final ObjectMapper mapper = new ObjectMapper();

    public McpAssetClientInternalController(
            AssetController assets, ServiceController services, ListScriptsUseCase scripts) {
        this.assets = assets;
        this.services = services;
        this.scripts = scripts;
    }

    /** One asset by id. */
    @PostMapping("/get-asset")
    public Map<String, Object> getAsset(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.McpAssetRequest request) {
        Principal caller = InternalCallers.principal(headers);
        UUID id = InternalCallers.uuid(request.assetId(), "assetId");
        return InternalCallers.authorized(caller, () -> json(assets.get(caller, id)));
    }

    /** One page of the tenant's scripts. */
    @PostMapping("/list-scripts")
    public Map<String, Object> listScripts(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.McpScriptsRequest request) {
        Principal caller = InternalCallers.principal(headers);
        PageRequest page = PageRequest.of(request.current(), request.size());
        return InternalCallers.authorized(
                caller, () -> json(scripts.page(caller, request.query(), page).map(InternalApi.ScriptRecord::of)));
    }

    /** One script by id. */
    @PostMapping("/get-script")
    public Map<String, Object> getScript(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.McpScriptRequest request) {
        Principal caller = InternalCallers.principal(headers);
        UUID id = InternalCallers.uuid(request.scriptId(), "scriptId");
        return InternalCallers.authorized(caller, () -> json(InternalApi.ScriptRecord.of(scripts.find(caller, id))));
    }

    /** One page of the tenant's service definitions. */
    @PostMapping("/list-services")
    public Map<String, Object> listServices(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.McpServicesRequest request) {
        Principal caller = InternalCallers.principal(headers);
        return InternalCallers.authorized(caller, () -> json(services.list(caller, request.current(), request.size())));
    }

    /** The tail of one service's log. */
    @PostMapping("/read-service-logs")
    public Map<String, Object> readServiceLogs(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.McpServiceLogsRequest request) {
        Principal caller = InternalCallers.principal(headers);
        Integer tail = request.tailLines();
        return InternalCallers.authorized(caller, () -> json(services.logs(caller, request.serviceId(), tail)));
    }

    /** Starts one service. */
    @PostMapping("/start-service")
    public void startService(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.McpServiceActionRequest request) {
        Principal caller = InternalCallers.principal(headers);
        InternalCallers.authorized(caller, () -> {
            services.start(caller, request.serviceId());
            return null;
        });
    }

    /** Stops one service. */
    @PostMapping("/stop-service")
    public void stopService(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.McpServiceActionRequest request) {
        Principal caller = InternalCallers.principal(headers);
        InternalCallers.authorized(caller, () -> {
            services.stop(caller, request.serviceId());
            return null;
        });
    }

    /** Restarts one service. */
    @PostMapping("/restart-service")
    public void restartService(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.McpServiceActionRequest request) {
        Principal caller = InternalCallers.principal(headers);
        InternalCallers.authorized(caller, () -> {
            services.restart(caller, request.serviceId());
            return null;
        });
    }

    /** Removes one service; the name has to be repeated to confirm. */
    @PostMapping("/delete-service")
    public void deleteService(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.McpServiceActionRequest request) {
        Principal caller = InternalCallers.principal(headers);
        InternalCallers.authorized(caller, () -> {
            services.delete(caller, request.serviceId(), request.confirmName());
            return null;
        });
    }

    /** The answer as the tool surface carries it: the JSON the owning service publishes. */
    private Map<String, Object> json(Object view) {
        return mapper.convertValue(view, AS_JSON);
    }
}
