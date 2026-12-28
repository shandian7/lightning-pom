// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { commonEn } from './common/messages-en';
import { screensEn } from '../screens/i18n/messages-en';
import { aiEn } from '../screens/ai/i18n/messages-en';
import { agentsEn } from '../screens/agents/i18n/messages-en';
import { dockerEn } from '../screens/agents/docker/i18n/messages-en';
import { assetsEn } from '../screens/assets/i18n/messages-en';
import { buildsEn } from '../screens/builds/i18n/messages-en';
import { organizationEn } from '../screens/organization/i18n/messages-en';
import { meEn } from '../screens/me/i18n/messages-en';
import { alertsEn } from '../screens/alerts/i18n/messages-en';
import { auditEn } from '../screens/audit/i18n/messages-en';
import { scriptsEn } from '../screens/scripts/i18n/messages-en';
import { transfersEn } from '../screens/transfers/i18n/messages-en';
import { upgradesEn } from '../screens/upgrades/i18n/messages-en';
import { registriesEn } from '../screens/registries/i18n/messages-en';
import { pipelineEn } from '../screens/pipeline/i18n/messages-en';
import type { MessageKey, zh } from './catalog';

/**
 * The English catalog, isolated in its own module so Vite emits it as a separate lazily fetched chunk.
 * The key type is tied to `zh` (`Record<MessageKey, string>`), so a missing or extra English key is a
 * compile error without importing `catalog-en` from any statically loaded module.
 */
export const en: Record<keyof typeof zh, string> = {
  ...commonEn,
  ...screensEn,
  ...aiEn,
  ...agentsEn,
  ...dockerEn,
  ...assetsEn,
  ...buildsEn,
  ...organizationEn,
  ...meEn,
  ...alertsEn,
  ...auditEn,
  ...scriptsEn,
  ...transfersEn,
  ...upgradesEn,
  ...registriesEn,
  ...pipelineEn,
};

export type { MessageKey };
