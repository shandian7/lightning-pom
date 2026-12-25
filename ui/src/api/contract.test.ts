// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { describe, expect, it } from 'vitest';
import { checkRecord } from './contract';

const AGENT = {
  id: 'a-1',
  name: 'edge',
  publicKeyFingerprint: 'SHA-256:pk',
  agentVersion: null,
  enrolledAtEpochMillis: Date.parse('2026-11-12T00:00:00Z'),
  lastSeenAtEpochMillis: null,
  revokedAtEpochMillis: null,
  versionMatches: true,
};

describe('the generated response contract', () => {
  it('accepts an answer that names every field the controller declares', () => {
    expect(checkRecord('AgentView', AGENT)).toEqual(AGENT);
  });

  it('throws in development when a field the controller declares is missing', () => {
    const { revokedAtEpochMillis: _unused, ...partial } = AGENT;
    expect(() => checkRecord('AgentView', partial)).toThrow(/missing 'revokedAtEpochMillis'/);
  });

  it('refuses a non-object answer instead of letting the screen read it', () => {
    expect(() => checkRecord('AgentView', null)).toThrow(/expected an object/);
  });

  it('throws in development when a field arrives as the wrong type', () => {
    expect(() =>
      checkRecord('AgentView', { ...AGENT, enrolledAtEpochMillis: '2026-11-12T00:00:00Z' }),
    ).toThrow(/'enrolledAtEpochMillis' expected a number/);
  });
});
