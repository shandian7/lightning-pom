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
            new MenuItem("org", MenuKind.PAGE, null, "#/org", "menu.org", null, 8),
            new MenuItem("me", MenuKind.PAGE, null, "#/me", "menu.me", null, 9),
            new MenuItem("alerts", MenuKind.PAGE, null, "#/alerts", "menu.alerts", null, 10),
            new MenuItem("registries", MenuKind.PAGE, null, "#/registries", "menu.registries", null, 11));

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
                    29));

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
