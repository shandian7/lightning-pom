// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { describe, expect, it } from 'vitest';
import * as agents from './agents';
import * as ai from './ai';
import * as api from './api';
import * as assets from './assets';
import * as audit from './audit';
import * as builds from './builds';
import * as docker from './docker';
import * as ipGeo from './ipGeo';
import * as monitoring from './monitoring';
import * as kb from './kb';
import * as mcp from './mcp';
import * as me from './me';
import * as ops from './ops';
import * as pipeline from './pipeline';
import * as scripts from './scripts';
import * as session from './session';
import * as tenants from './tenants';
import * as transfers from './transfers';

/**
 * The console imports `./api` and nothing else; the per-domain modules are the implementation behind that
 * facade. Two things the split can get wrong are invisible to a single screen: a domain member the facade
 * forgot to re-export (only the screen that calls it goes red) and a boundary helper that leaked into the
 * public surface (every importer could then bypass the CSRF/classification path). Both are pinned here,
 * and `toBe` rather than a shape comparison: a wrapper would be a second implementation of the same route.
 */

const DOMAINS = {
  ai,
  agents,
  assets,
  audit,
  builds,
  docker,
  ipGeo,
  kb,
  monitoring,
  mcp,
  me,
  ops,
  pipeline,
  scripts,
  session,
  tenants,
  transfers,
} as const;

const facade = api as unknown as Record<string, unknown>;

/** Helpers the domain modules share but a screen must never call directly. */
const INTERNAL = [
  'answered',
  'call',
  'classify',
  'pageUrl',
  'noContent',
  'post',
  'write',
  'defaultSentence',
  'kindOfStatus',
];

describe('the api facade after the per-domain split', () => {
  it('re-exports every domain member as the very same binding', () => {
    for (const [domainName, domain] of Object.entries(DOMAINS)) {
      const members = domain as unknown as Record<string, unknown>;
      for (const member of Object.keys(members)) {
        expect(facade[member], `${domainName}.${member} is missing from ./api`).toBe(
          members[member],
        );
      }
    }
  });

  it('keeps the contract-boundary names the screens import', () => {
    expect(typeof api.isFailure).toBe('function');
    expect(api.DEFAULT_PAGE_SIZE).toBe(10);
    expect(typeof api.takeCsrfKey).toBe('function');
    // The compile-time witnesses are values, and the facade is where the console re-exports them.
    expect(api.codedKeysAreContractCodes).toBe(true);
    expect(api.contractCodesAreMappedOrRegistered).toBe(true);
    expect(api.locallyEmittedCodesAreOutsideTheScannedShape).toBe(true);
    expect(api.protocolCodesAreMappedOrRegistered).toBe(true);
    expect(api.filterPathsAreOutsideTheGeneratedRoutes).toBe(true);
  });

  it('keeps the request-boundary helpers out of the facade', () => {
    for (const name of INTERNAL) {
      expect(facade[name], `${name} leaked out of core.ts into the public api`).toBeUndefined();
    }
  });
});
