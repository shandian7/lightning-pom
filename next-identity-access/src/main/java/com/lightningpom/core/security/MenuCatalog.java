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
package com.lightningpom.core.security;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** The page and button catalog the migration seeds and the bootstrap copies. */
public final class MenuCatalog {

    private static final List<MenuItem> PAGES = List.of(
            new MenuItem("home", MenuKind.PAGE, null, "#/home", "menu.home", null, 0),
            new MenuItem("agents", MenuKind.PAGE, null, "#/agents", "menu.agents", null, 1),
            new MenuItem("assets", MenuKind.PAGE, null, "#/assets", "menu.assets", null, 2),
            new MenuItem("scripts", MenuKind.PAGE, null, "#/scripts", "menu.scripts", null, 3),
            new MenuItem("builds", MenuKind.PAGE, null, "#/builds", "menu.builds", null, 4),
            new MenuItem("audit", MenuKind.PAGE, null, "#/audit", "menu.audit", null, 5),
            new MenuItem("pipelines", MenuKind.PAGE, null, "#/pipelines", "menu.pipelines", null, 6),
            new MenuItem("kb", MenuKind.PAGE, null, "#/kb", "menu.kb", null, 7),
            new MenuItem("org", MenuKind.PAGE, null, "#/org", "menu.org", null, 8),
            new MenuItem("me", MenuKind.PAGE, null, "#/me", "menu.me", null, 9),
            new MenuItem("alerts", MenuKind.PAGE, null, "#/alerts", "menu.alerts", null, 10),
            new MenuItem("registries", MenuKind.PAGE, null, "#/registries", "menu.registries", null, 11),
            new MenuItem("ai", MenuKind.PAGE, null, "#/ai", "menu.ai", null, 12));

    private static final List<MenuItem> BUTTONS = List.of(
            new MenuItem(
                    "agents.enroll",
                    MenuKind.BUTTON,
                    "agents",
                    null,
                    "menu.agents.enroll",
                    Action.CREATE_ENROLLMENT_CODE,
                    10),
            new MenuItem(
                    "agents.revoke", MenuKind.BUTTON, "agents", null, "menu.agents.revoke", Action.REVOKE_AGENT, 11),
            new MenuItem(
                    "agents.dispatch",
                    MenuKind.BUTTON,
                    "agents",
                    null,
                    "menu.agents.dispatch",
                    Action.DISPATCH_COMMAND,
                    12),
            new MenuItem(
                    "agents.abort", MenuKind.BUTTON, "agents", null, "menu.agents.abort", Action.ABORT_COMMAND, 13),
            new MenuItem(
                    "assets.create", MenuKind.BUTTON, "assets", null, "menu.assets.create", Action.MANAGE_ASSETS, 14),
            new MenuItem("assets.files", MenuKind.BUTTON, "assets", null, "menu.assets.files", Action.READ_FILES, 15),
            new MenuItem(
                    "assets.terminal",
                    MenuKind.BUTTON,
                    "assets",
                    null,
                    "menu.assets.terminal",
                    Action.OPEN_TERMINAL,
                    16),
            new MenuItem(
                    "scripts.create",
                    MenuKind.BUTTON,
                    "scripts",
                    null,
                    "menu.scripts.create",
                    Action.MANAGE_SCRIPTS,
                    17),
            new MenuItem(
                    "builds.create", MenuKind.BUTTON, "builds", null, "menu.builds.create", Action.MANAGE_BUILDS, 18),
            new MenuItem("builds.run", MenuKind.BUTTON, "builds", null, "menu.builds.run", Action.MANAGE_BUILDS, 19),
            new MenuItem(
                    "builds.cancel", MenuKind.BUTTON, "builds", null, "menu.builds.cancel", Action.MANAGE_BUILDS, 20),
            new MenuItem(
                    "transfers.cancel",
                    MenuKind.BUTTON,
                    "agents",
                    null,
                    "menu.transfers.cancel",
                    Action.CANCEL_TRANSFER,
                    21),
            new MenuItem("org.invite", MenuKind.BUTTON, "org", null, "menu.org.invite", Action.MANAGE_INVITATIONS, 22),
            new MenuItem("org.roles", MenuKind.BUTTON, "org", null, "menu.org.roles", Action.MANAGE_MEMBERSHIP, 23),
            new MenuItem(
                    "alerts.rule.write", MenuKind.BUTTON, "alerts", null, "menu.alerts.rule", Action.MANAGE_ALERTS, 24),
            new MenuItem(
                    "alerts.channel.write",
                    MenuKind.BUTTON,
                    "alerts",
                    null,
                    "menu.alerts.channel",
                    Action.MANAGE_ALERT_CHANNELS,
                    25),
            new MenuItem(
                    "alerts.delivery.resend",
                    MenuKind.BUTTON,
                    "alerts",
                    null,
                    "menu.alerts.resend",
                    Action.MANAGE_ALERTS,
                    26),
            new MenuItem(
                    "builds.rollback",
                    MenuKind.BUTTON,
                    "builds",
                    null,
                    "menu.builds.rollback",
                    Action.MANAGE_RELEASE_ROLLBACK,
                    27),
            new MenuItem(
                    "registries.create",
                    MenuKind.BUTTON,
                    "registries",
                    null,
                    "menu.registries.create",
                    Action.MANAGE_DOCKER_REGISTRY,
                    28),
            new MenuItem(
                    "registries.delete",
                    MenuKind.BUTTON,
                    "registries",
                    null,
                    "menu.registries.delete",
                    Action.MANAGE_DOCKER_REGISTRY,
                    29),
            new MenuItem(
                    "pipelines.create",
                    MenuKind.BUTTON,
                    "pipelines",
                    null,
                    "menu.pipelines.create",
                    Action.MANAGE_PIPELINES,
                    30),
            new MenuItem(
                    "pipelines.edit",
                    MenuKind.BUTTON,
                    "pipelines",
                    null,
                    "menu.pipelines.edit",
                    Action.MANAGE_PIPELINES,
                    31),
            new MenuItem(
                    "pipelines.delete",
                    MenuKind.BUTTON,
                    "pipelines",
                    null,
                    "menu.pipelines.delete",
                    Action.MANAGE_PIPELINES,
                    32),
            new MenuItem(
                    "pipelines.copy",
                    MenuKind.BUTTON,
                    "pipelines",
                    null,
                    "menu.pipelines.copy",
                    Action.MANAGE_PIPELINES,
                    33),
            new MenuItem(
                    "pipelines.run",
                    MenuKind.BUTTON,
                    "pipelines",
                    null,
                    "menu.pipelines.run",
                    Action.RUN_PIPELINES,
                    34),
            new MenuItem(
                    "pipelines.cancel",
                    MenuKind.BUTTON,
                    "pipelines",
                    null,
                    "menu.pipelines.cancel",
                    Action.CANCEL_PIPELINES,
                    35),
            new MenuItem(
                    "pipelines.rerun",
                    MenuKind.BUTTON,
                    "pipelines",
                    null,
                    "menu.pipelines.rerun",
                    Action.RUN_PIPELINES,
                    36),
            new MenuItem(
                    "pipelines.download",
                    MenuKind.BUTTON,
                    "pipelines",
                    null,
                    "menu.pipelines.download",
                    Action.READ_PIPELINE_DETAILS,
                    37),
            new MenuItem(
                    "pipelines.logs",
                    MenuKind.BUTTON,
                    "pipelines",
                    null,
                    "menu.pipelines.logs",
                    Action.READ_PIPELINE_DETAILS,
                    38),
            new MenuItem(
                    "pipelines.approve",
                    MenuKind.BUTTON,
                    "pipelines",
                    null,
                    "menu.pipelines.approve",
                    Action.APPROVE_PIPELINES,
                    39),
            new MenuItem(
                    "pipelines.chains",
                    MenuKind.BUTTON,
                    "pipelines",
                    null,
                    "menu.pipelines.chains",
                    Action.MANAGE_PIPELINE_CHAINS,
                    40),
            new MenuItem(
                    "pipelines.grants",
                    MenuKind.BUTTON,
                    "pipelines",
                    null,
                    "menu.pipelines.grants",
                    Action.MANAGE_PIPELINE_GRANTS,
                    41),
            new MenuItem(
                    "pipelines.templates",
                    MenuKind.BUTTON,
                    "pipelines",
                    null,
                    "menu.pipelines.templates",
                    Action.MANAGE_PIPELINE_TEMPLATES,
                    42),
            new MenuItem(
                    "pipelines.quota",
                    MenuKind.BUTTON,
                    "pipelines",
                    null,
                    "menu.pipelines.quota",
                    Action.MANAGE_PIPELINE_QUOTA,
                    43),
            new MenuItem(
                    "ai.provider.write",
                    MenuKind.BUTTON,
                    "ai",
                    null,
                    "menu.ai.provider.write",
                    Action.MANAGE_AI_PROVIDERS,
                    44),
            new MenuItem(
                    "ai.tenant_model.write",
                    MenuKind.BUTTON,
                    "ai",
                    null,
                    "menu.ai.tenantModel.write",
                    Action.MANAGE_TENANT_AI_MODELS,
                    45));

    private MenuCatalog() {}

    public static List<MenuItem> all() {
        List<MenuItem> out = new ArrayList<>(PAGES.size() + BUTTONS.size());
        out.addAll(PAGES);
        out.addAll(BUTTONS);
        return List.copyOf(out);
    }

    /** Every page is visible to a built-in role; a button is visible when its action is granted. */
    public static Set<String> menusFor(Set<Action> actions) {
        Set<String> out = new LinkedHashSet<>();
        for (MenuItem page : PAGES) {
            out.add(page.code());
        }
        for (MenuItem button : BUTTONS) {
            if (actions.contains(button.action())) {
                out.add(button.code());
            }
        }
        return Set.copyOf(out);
    }
}
