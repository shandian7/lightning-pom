// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { describe, expect, it } from 'vitest';
import { zh, type MessageKey } from './catalog';
import { en } from './catalog-en';
import { commonZh } from './common/messages-zh';
import { commonEn } from './common/messages-en';
import { screensZh } from '../screens/i18n/messages-zh';
import { screensEn } from '../screens/i18n/messages-en';
import { aiZh } from '../screens/ai/i18n/messages-zh';
import { aiEn } from '../screens/ai/i18n/messages-en';
import { agentsZh } from '../screens/agents/i18n/messages-zh';
import { agentsEn } from '../screens/agents/i18n/messages-en';
import { dockerZh } from '../screens/agents/docker/i18n/messages-zh';
import { dockerEn } from '../screens/agents/docker/i18n/messages-en';
import { assetsZh } from '../screens/assets/i18n/messages-zh';
import { assetsEn } from '../screens/assets/i18n/messages-en';
import { buildsZh } from '../screens/builds/i18n/messages-zh';
import { buildsEn } from '../screens/builds/i18n/messages-en';
import { organizationZh } from '../screens/organization/i18n/messages-zh';
import { organizationEn } from '../screens/organization/i18n/messages-en';
import { meZh } from '../screens/me/i18n/messages-zh';
import { meEn } from '../screens/me/i18n/messages-en';
import { alertsZh } from '../screens/alerts/i18n/messages-zh';
import { alertsEn } from '../screens/alerts/i18n/messages-en';
import { auditZh } from '../screens/audit/i18n/messages-zh';
import { auditEn } from '../screens/audit/i18n/messages-en';
import { scriptsZh } from '../screens/scripts/i18n/messages-zh';
import { scriptsEn } from '../screens/scripts/i18n/messages-en';
import { transfersZh } from '../screens/transfers/i18n/messages-zh';
import { transfersEn } from '../screens/transfers/i18n/messages-en';
import { upgradesZh } from '../screens/upgrades/i18n/messages-zh';
import { upgradesEn } from '../screens/upgrades/i18n/messages-en';
import { registriesZh } from '../screens/registries/i18n/messages-zh';
import { registriesEn } from '../screens/registries/i18n/messages-en';
import { pipelineEn } from '../screens/pipeline/i18n/messages-en';
import { pipelineZh } from '../screens/pipeline/i18n/messages-zh';

/**
 * The split into per-feature shards is only safe while the shards still behave like the one file they
 * replaced. These guards are the contract: every key lives in exactly one shard, the assembled catalog
 * has the same key set as the shards, and the two languages still agree.
 */
/**
 * The namespace each shard owns. A key that lands in another shard's file is the other mistake a split
 * invites (a copy-paste that quietly shadows the real entry), so the guard states the ownership outright.
 */
const SHARD_NAMESPACES: Record<string, readonly string[]> = {
  commonZh: [
    'common',
    'failure',
    'app',
    'nav',
    'result',
    'permission',
    'reconnect',
    'shell',
    'chart',
    'enum',
  ],
  screensZh: ['home', 'system', 'mcp', 'kb'],
  aiZh: ['ai', 'menu'],
  agentsZh: ['agents', 'services', 'batch', 'enroll', 'revoke'],
  dockerZh: ['docker'],
  assetsZh: ['assets', 'files', 'terminal'],
  buildsZh: ['builds'],
  organizationZh: ['org', 'variables'],
  meZh: ['me', 'mfa', 'rotate', 'signIn', 'who', 'acceptInvite', 'mfaVerify', 'account'],
  alertsZh: ['alerts'],
  auditZh: ['audit', 'chain', 'usage', 'ops'],
  scriptsZh: ['scripts'],
  transfersZh: ['transfers', 'ledger', 'push', 'pull'],
  upgradesZh: ['upgrades', 'upgrade'],
  registriesZh: ['registries'],
  pipelineZh: ['menu', 'pipelines'],
};

const ZH_BY_NAME: Record<string, Record<string, unknown>> = {
  commonZh,
  screensZh,
  aiZh,
  agentsZh,
  dockerZh,
  assetsZh,
  buildsZh,
  organizationZh,
  meZh,
  alertsZh,
  auditZh,
  scriptsZh,
  transfersZh,
  upgradesZh,
  registriesZh,
  pipelineZh,
};

const ZH_SHARDS = [
  commonZh,
  screensZh,
  aiZh,
  agentsZh,
  dockerZh,
  assetsZh,
  buildsZh,
  organizationZh,
  meZh,
  alertsZh,
  auditZh,
  scriptsZh,
  transfersZh,
  upgradesZh,
  registriesZh,
  pipelineZh,
] as const;

const EN_SHARDS = [
  commonEn,
  screensEn,
  aiEn,
  agentsEn,
  dockerEn,
  assetsEn,
  buildsEn,
  organizationEn,
  meEn,
  alertsEn,
  auditEn,
  scriptsEn,
  transfersEn,
  upgradesEn,
  registriesEn,
  pipelineEn,
] as const;

describe('the assembled catalog', () => {
  it('carries every shard key exactly once', () => {
    const keys = ZH_SHARDS.flatMap((shard) => Object.keys(shard));
    const unique = new Set(keys);
    expect(unique.size).toBe(keys.length);
    expect(unique.size).toBe(Object.keys(zh).length);
  });

  it('agrees with the shards key for key', () => {
    const shardKeys = new Set(ZH_SHARDS.flatMap((shard) => Object.keys(shard)));
    const catalogKeys = new Set(Object.keys(zh));
    expect(catalogKeys).toEqual(shardKeys);
  });

  it('keeps the two languages on the same key set', () => {
    const enKeys = new Set(Object.keys(en));
    const zhKeys = new Set(Object.keys(zh));
    expect(enKeys).toEqual(zhKeys);
    // The English side is typed against the Chinese key set; a shard that omits one is a compile error,
    // and this catches a shard that adds one the other language never got.
    expect(Object.keys(en).every((key) => zhKeys.has(key as MessageKey))).toBe(true);
  });

  it('carries every English shard key exactly once', () => {
    // The catalog spreads the shards in order, so a repeated English key would be silently overwritten;
    // the Chinese guard alone cannot see it.
    const keys = EN_SHARDS.flatMap((shard) => Object.keys(shard));
    expect(new Set(keys).size).toBe(keys.length);
    expect(new Set(keys)).toEqual(new Set(Object.keys(en)));
  });

  it('keeps every key inside its own shard namespace', () => {
    for (const [name, namespaces] of Object.entries(SHARD_NAMESPACES)) {
      const shard = ZH_BY_NAME[name];
      expect(shard, `${name} is not in ZH_BY_NAME`).toBeDefined();
      for (const key of Object.keys(shard ?? {})) {
        expect(namespaces, `${key} is outside ${name}'s namespace`).toContain(key.split('.')[0]);
      }
    }
  });

  it('leaves no shard empty', () => {
    for (const shard of [...ZH_SHARDS, ...EN_SHARDS]) {
      expect(Object.keys(shard).length).toBeGreaterThan(0);
    }
  });

  it('gives every key the same placeholders in both languages', () => {
    // A deleted {name} cannot fail the key-set guard above, but it reaches the operator as a raw
    // "{name}" in one language only. The placeholder set is part of the message's contract.
    const placeholders = (value: unknown): string[] =>
      typeof value === 'string'
        ? [...value.matchAll(/\{([a-zA-Z][\w]*)\}/g)]
            .map((match) => match[1])
            .filter((name): name is string => name !== undefined)
            .sort()
        : [];
    for (const key of Object.keys(zh) as MessageKey[]) {
      expect(placeholders(en[key]), `${key} placeholder mismatch`).toEqual(placeholders(zh[key]));
    }
  });
});
