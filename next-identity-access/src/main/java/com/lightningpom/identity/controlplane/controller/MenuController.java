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

import com.lightningpom.core.security.Principal;
import com.lightningpom.identity.core.usecase.ListMenusUseCase;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The page and button catalog; role writes bind codes from here. */
@RestController
@RequestMapping(path = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
public class MenuController {

    private final ListMenusUseCase menus;

    public MenuController(ListMenusUseCase menus) {
        this.menus = menus;
    }

    @GetMapping(path = "/menus")
    public List<MenuView> list(@AuthenticationPrincipal Principal caller) {
        return menus.list(caller).stream()
                .map(menu -> new MenuView(
                        menu.code(),
                        menu.kind().name(),
                        menu.parentCode(),
                        menu.route(),
                        menu.titleKey(),
                        menu.action() == null ? null : menu.action().name(),
                        menu.orderNo()))
                .toList();
    }

    public record MenuView(
            String code,
            String kind,
            String parentCode,
            String route,
            String titleKey,
            String actionCode,
            int orderNo) {}
}
