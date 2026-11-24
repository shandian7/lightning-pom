package com.lightningpom.core.security;

import java.util.Objects;

/** One stable menu entry. Titles are dictionary keys; a button names the action it exposes. */
public record MenuItem(
        String code, MenuKind kind, String parentCode, String route, String titleKey, Action action, int orderNo) {

    public MenuItem {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(titleKey, "titleKey");
        if (kind == MenuKind.PAGE && (route == null || route.isBlank())) {
            throw new IllegalArgumentException("a page menu entry needs a route");
        }
        if (kind == MenuKind.BUTTON && action == null) {
            throw new IllegalArgumentException("a button menu entry needs an action");
        }
    }
}
