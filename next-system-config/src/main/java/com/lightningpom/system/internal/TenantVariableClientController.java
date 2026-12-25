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
package com.lightningpom.system.internal;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.DeleteTenantVariableUseCase;
import com.lightningpom.core.usecase.ListTenantVariablesUseCase;
import com.lightningpom.core.usecase.SetTenantVariableUseCase;
import com.lightningpom.core.variable.TenantVariable;
import com.lightningpom.platform.controlplane.security.InternalCallers;
import java.time.Instant;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The tenant variables, as the identity service reaches them for the console.
 *
 * <p>The rows are this service's; the console's routes stay in identity and cross through this door. The
 * caller's identity travels in the same internal headers the other service-to-service calls use.
 */
@RestController
@RequestMapping("/internal/tenant-variable-client")
public class TenantVariableClientController {

    private final ListTenantVariablesUseCase list;
    private final SetTenantVariableUseCase set;
    private final DeleteTenantVariableUseCase delete;

    public TenantVariableClientController(
            ListTenantVariablesUseCase list, SetTenantVariableUseCase set, DeleteTenantVariableUseCase delete) {
        this.list = list;
        this.set = set;
        this.delete = delete;
    }

    @PostMapping("/page")
    public PageResult<TenantVariable> page(@RequestHeader HttpHeaders headers, @RequestBody PageRequestDto request) {
        Principal caller = InternalCallers.principal(headers);
        PageRequest page = PageRequest.of(request.current(), request.size());
        return InternalCallers.authorized(caller, () -> list.page(caller, page));
    }

    @PostMapping("/set")
    public TenantVariable set(@RequestHeader HttpHeaders headers, @RequestBody SetRequest request) {
        Principal caller = InternalCallers.principal(headers);
        Instant now = Instant.ofEpochMilli(request.nowEpochMillis());
        return InternalCallers.authorized(
                caller, () -> set.set(caller, request.key(), request.value(), request.secret(), now));
    }

    @PostMapping("/delete")
    public DeletedResponse delete(@RequestHeader HttpHeaders headers, @RequestBody DeleteRequest request) {
        Principal caller = InternalCallers.principal(headers);
        Instant now = Instant.ofEpochMilli(request.nowEpochMillis());
        boolean removed = InternalCallers.authorized(caller, () -> delete.delete(caller, request.key(), now));
        return new DeletedResponse(removed);
    }

    public record PageRequestDto(Integer current, Integer size) {}

    public record SetRequest(String key, String value, boolean secret, long nowEpochMillis) {}

    public record DeleteRequest(String key, long nowEpochMillis) {}

    public record DeletedResponse(boolean removed) {}
}
