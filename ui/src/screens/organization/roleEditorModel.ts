// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { RoleScopeBody, RoleView } from '../../api/api';

export const SLUG_PATTERN = /^[a-z0-9][a-z0-9-]{0,63}$/;

export type EditorValues = {
  slug: string;
  menus: string[];
  actions: string[];
  template?: string | undefined;
};

export function snapshot(values: Partial<EditorValues> | undefined): EditorValues {
  return {
    slug: values?.slug ?? '',
    menus: values?.menus ?? [],
    actions: values?.actions ?? [],
    template: values?.template ?? '',
  };
}

export function scopeBodies(role: RoleView): RoleScopeBody[] {
  return Object.entries(role.scopes).map(([resourceType, scope]) => ({
    resourceType,
    kind: scope.kind,
    ids: scope.ids,
  }));
}

/**
 * The actions a role carries: everything its selected menus require, plus the actions the operator ticked
 * by hand. Kept as a named function so the rule - hand-picked survives a menu switch, menu-derived goes
 * with its menu - is stated once and testable without driving the antd multi-select.
 */
export function mergedRoleActions(required: Iterable<string>, manual: Iterable<string>): string[] {
  return Array.from(new Set([...manual, ...required]));
}
