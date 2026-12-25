// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { commonEn } from './common/messages-en';
import { commonZh } from './common/messages-zh';
import { screensEn } from '../screens/i18n/messages-en';
import { screensZh } from '../screens/i18n/messages-zh';
import { aiEn } from '../screens/ai/i18n/messages-en';
import { aiZh } from '../screens/ai/i18n/messages-zh';
import { agentsEn } from '../screens/agents/i18n/messages-en';
import { agentsZh } from '../screens/agents/i18n/messages-zh';
import { dockerEn } from '../screens/agents/docker/i18n/messages-en';
import { dockerZh } from '../screens/agents/docker/i18n/messages-zh';
import { assetsEn } from '../screens/assets/i18n/messages-en';
import { assetsZh } from '../screens/assets/i18n/messages-zh';
import { buildsEn } from '../screens/builds/i18n/messages-en';
import { buildsZh } from '../screens/builds/i18n/messages-zh';
import { organizationEn } from '../screens/organization/i18n/messages-en';
import { organizationZh } from '../screens/organization/i18n/messages-zh';
import { meEn } from '../screens/me/i18n/messages-en';
import { meZh } from '../screens/me/i18n/messages-zh';
import { alertsEn } from '../screens/alerts/i18n/messages-en';
import { alertsZh } from '../screens/alerts/i18n/messages-zh';
import { auditEn } from '../screens/audit/i18n/messages-en';
import { auditZh } from '../screens/audit/i18n/messages-zh';
import { scriptsEn } from '../screens/scripts/i18n/messages-en';
import { scriptsZh } from '../screens/scripts/i18n/messages-zh';
import { transfersEn } from '../screens/transfers/i18n/messages-en';
import { transfersZh } from '../screens/transfers/i18n/messages-zh';
import { upgradesEn } from '../screens/upgrades/i18n/messages-en';
import { upgradesZh } from '../screens/upgrades/i18n/messages-zh';
import { registriesEn } from '../screens/registries/i18n/messages-en';
import { pipelineEn } from '../screens/pipeline/i18n/messages-en';
import { pipelineZh } from '../screens/pipeline/i18n/messages-zh';
import { registriesZh } from '../screens/registries/i18n/messages-zh';

/**
 * The catalog is assembled from one shard per feature folder (plus the shared layer here). Keeping the
 * shards apart is what lets a screen's wording live beside its code; assembling them in one place is what
 * keeps a single key space, so `t(key)` stays type-checked against exactly the keys that exist.
 *
 * A shard may only define its own namespace. `catalog.test.ts` fails the build on a key that lands in the
 * wrong shard or appears twice - the two mistakes a physical split makes easy.
 */
export const zh = {
  ...commonZh,
  ...screensZh,
  ...aiZh,
  ...agentsZh,
  ...dockerZh,
  ...assetsZh,
  ...buildsZh,
  ...organizationZh,
  ...meZh,
  ...alertsZh,
  ...auditZh,
  ...scriptsZh,
  ...transfersZh,
  ...upgradesZh,
  ...registriesZh,
  ...pipelineZh,
};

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

export type MessageKey = keyof typeof zh;
