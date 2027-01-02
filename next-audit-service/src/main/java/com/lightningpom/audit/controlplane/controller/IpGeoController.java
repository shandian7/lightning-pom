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
package com.lightningpom.audit.controlplane.controller;

import com.lightningpom.audit.core.geo.IpGeoDatasetFetcher;
import com.lightningpom.audit.core.geo.IpGeoService;
import com.lightningpom.core.security.Principal;
import java.time.Clock;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Maintenance of the platform-wide IP geo dataset. Both writes are platform-administrator operations and
 * leave an audit record; neither touches the audit chain itself, so logs stay immutable.
 */
@RestController
@RequestMapping("/api/v1/ip-geo")
public class IpGeoController {

    private final IpGeoService geo;
    private final IpGeoDatasetFetcher fetcher;
    private final Clock clock;

    public IpGeoController(IpGeoService geo, IpGeoDatasetFetcher fetcher, Clock clock) {
        this.geo = geo;
        this.fetcher = fetcher;
        this.clock = clock;
    }

    @GetMapping
    public IpGeoService.IpGeoStatusView status(@AuthenticationPrincipal Principal caller) {
        return geo.status(caller);
    }

    @PostMapping("/import")
    public IpGeoService.IpGeoStatusView importDataset(
            @AuthenticationPrincipal Principal caller, @RequestBody IpGeoImportBody body) {
        if (body == null || body.content() == null) {
            throw new IllegalArgumentException("a dataset content is required");
        }
        return geo.importManual(caller, body.fileName(), body.content(), clock.instant());
    }

    @PostMapping("/update")
    public IpGeoService.IpGeoStatusView refresh(@AuthenticationPrincipal Principal caller) {
        return geo.refreshRemote(caller, fetcher, clock.instant());
    }

    public record IpGeoImportBody(String fileName, String content) {}
}
