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
package com.lightningpom.identity.controlplane.controller;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.variable.TenantVariable;
import com.lightningpom.identity.client.TenantVariableClient;
import com.lightningpom.identity.core.identity.UserDirectory;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The tenant's environment variables: names, never values.
 *
 * <p>The read returns the name, whether the value is sealed, and who touched it last - the same shape the asset
 * registry's list keeps, and for the same reason: a page that showed a plaintext value would make the console a
 * second copy of the configuration, and a page that showed a sealed one would have to decrypt it to be useful.
 *
 * <p>Writes are PUT under the name. A variable is a namespace entry rather than a resource with a life cycle:
 * re-declaring {@code DB_HOST} means the new value, and the answer says whether it replaced one so a console can
 * word the notice.
 */
@RestController
@RequestMapping("/api/v1/tenant-variables")
public class TenantVariableController {

    private final TenantVariableClient variables;

    private final Clock clock;
    private final UserDirectory users;

    public TenantVariableController(TenantVariableClient variables, Clock clock, UserDirectory users) {
        this.variables = variables;
        this.clock = clock;
        this.users = users;
    }

    @GetMapping
    public PageResult<TenantVariableView> page(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        PageResult<TenantVariable> page = variables.page(caller, PageRequest.of(current, size));
        Map<String, String> names = users.namesOf(page.records().stream()
                .<String>mapMulti((variable, target) -> target.accept(variable.updatedBy()))
                .toList());
        return page.map(variable -> TenantVariableView.of(variable, names));
    }

    @PutMapping("/{key}")
    public TenantVariableView set(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String key,
            @RequestBody TenantVariableWrite body) {
        TenantVariable variable =
                variables.set(caller, key, body.value(), Boolean.TRUE.equals(body.secret()), clock.instant());
        return TenantVariableView.of(variable, users.namesOf(List.of(variable.updatedBy())));
    }

    @DeleteMapping("/{key}")
    public TenantVariableDeleted delete(@AuthenticationPrincipal Principal caller, @PathVariable String key) {
        return new TenantVariableDeleted(key, variables.delete(caller, key, clock.instant()));
    }

    /**
     * What the read面 may show: the name, whether it is sealed, and who touched it last. Never a value. The
     * readable name rides beside the id; it is absent when no account answers, and the console keeps the id.
     */
    public record TenantVariableView(
            String key, boolean secret, long updatedAtEpochMillis, String updatedBy, String updatedByName) {

        static TenantVariableView of(TenantVariable variable, Map<String, String> names) {
            return new TenantVariableView(
                    variable.key(),
                    variable.isSecret(),
                    variable.updatedAt().toEpochMilli(),
                    variable.updatedBy(),
                    names.get(variable.updatedBy()));
        }
    }

    /** {@code secret} defaults to false: a caller that does not say stores a plaintext value. */
    public record TenantVariableWrite(String value, Boolean secret) {}

    public record TenantVariableDeleted(String key, boolean removed) {}
}
