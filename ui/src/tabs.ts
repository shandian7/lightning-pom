// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The console's fourteen screens, and the URL fragment that names one.
 *
 * <p>Deep links are a property of an operator console: a link to the audit chain or to one tenant's members
 * is how an incident is handed over, and before this the only addressable state was the invitation query
 * parameter. An unknown or absent fragment keeps the historical default rather than rendering an error
 * screen. This module is the vocabulary the shell, the menu and the fragment reader share - the state that
 * follows the URL lives in `App`.
 */
export const TABS = [
  'home',
  'ai',
  'mcp',
  'kb',
  'agents',
  'assets',
  'scripts',
  'builds',
  'pipelines',
  'registries',
  'alerts',
  'audit',
  'org',
  'upgrades',
  'system',
  'me',
] as const;

export type Tab = (typeof TABS)[number];

/** The catalog code a tab binds for menu visibility; `me` is always visible. */
export const TAB_MENUS: Record<Tab, string> = {
  home: 'home',
  ai: 'ai',
  mcp: 'mcp',
  kb: 'kb',
  agents: 'agents',
  assets: 'assets',
  scripts: 'scripts',
  builds: 'builds',
  pipelines: 'pipelines',
  registries: 'registries',
  alerts: 'alerts',
  audit: 'audit',
  org: 'org',
  upgrades: 'upgrades',
  system: 'system',
  me: 'me',
};

/**
 * The fragment as segments, e.g. `#/agents/ag-1/docker` -> ['agents', 'ag-1', 'docker'].
 *
 * <p>A screen may own a second and third segment: the organisation screen addresses its sections and the
 * machine screen addresses one machine and its tab. The desktop shape and every historical one-segment link
 * keep working because the first segment is still the screen.
 */
export function routeFromHash(hash: string): string[] {
  return hash
    .replace(/^#\/?/, '')
    .split('/')
    .filter((segment) => segment.length > 0);
}

/**
 * The screen a URL fragment names. An unknown or absent fragment keeps the historical default rather than
 * rendering an error screen.
 */
export function tabFromHash(hash: string): Tab {
  const [name] = routeFromHash(hash);
  return (TABS as readonly string[]).includes(name ?? '') ? (name as Tab) : 'home';
}
