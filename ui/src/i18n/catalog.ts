// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { commonZh } from './common/messages-zh';
import { screensZh } from '../screens/i18n/messages-zh';
import { aiZh } from '../screens/ai/i18n/messages-zh';
import { agentsZh } from '../screens/agents/i18n/messages-zh';
import { dockerZh } from '../screens/agents/docker/i18n/messages-zh';
import { assetsZh } from '../screens/assets/i18n/messages-zh';
import { buildsZh } from '../screens/builds/i18n/messages-zh';
import { organizationZh } from '../screens/organization/i18n/messages-zh';
import { meZh } from '../screens/me/i18n/messages-zh';
import { alertsZh } from '../screens/alerts/i18n/messages-zh';
import { auditZh } from '../screens/audit/i18n/messages-zh';
import { scriptsZh } from '../screens/scripts/i18n/messages-zh';
import { transfersZh } from '../screens/transfers/i18n/messages-zh';
import { upgradesZh } from '../screens/upgrades/i18n/messages-zh';
import { pipelineZh } from '../screens/pipeline/i18n/messages-zh';
import { registriesZh } from '../screens/registries/i18n/messages-zh';

/**
 * The catalog is assembled from one shard per feature folder (plus the shared layer here). Keeping the
 * shards apart is what lets a screen's wording live beside its code; assembling them in one place is what
 * keeps a single key space, so `t(key)` stays type-checked against exactly the keys that exist.
 *
 * A shard may only define its own namespace. `catalog.test.ts` fails the build on a key that lands in the
 * wrong shard or appears twice - the two mistakes a physical split makes easy.
 *
 * Only Chinese is assembled statically here. It is the default and fallback language, and keeping it the
 * only static catalog is what keeps English out of the first-paint closure: English lives in
 * `catalog-en.ts`, loaded on demand through `ensureEnglishCatalog` in `i18n.ts`.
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

export type MessageKey = keyof typeof zh;
