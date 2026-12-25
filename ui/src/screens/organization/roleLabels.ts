// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { t, type MessageKey } from '../../i18n/i18n';

/** The page codes the sidebar owns; a page's label is the same word the navigation uses. */
const PAGE_LABELS: Record<string, MessageKey> = {
  home: 'nav.home',
  kb: 'nav.kb',
  ai: 'nav.ai',
  agents: 'nav.agents',
  assets: 'nav.assets',
  scripts: 'nav.scripts',
  builds: 'nav.builds',
  registries: 'nav.registries',
  alerts: 'nav.alerts',
  audit: 'nav.audit',
  org: 'nav.org',
  system: 'nav.system',
  me: 'nav.me',
};

export function rolePageLabel(code: string): string {
  const key = PAGE_LABELS[code];
  return key === undefined ? code : t(key);
}
