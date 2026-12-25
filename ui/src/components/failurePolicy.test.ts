// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { describe, expect, it } from 'vitest';
import type { Failure } from '../api/api';
import { escalatedFailure, shouldEscalate } from './failurePolicy';

const UNREACHABLE: Failure = {
  kind: 'unreachable',
  code: null,
  message: { key: 'failure.unreachable' },
};

const FORBIDDEN: Failure = {
  kind: 'forbidden',
  code: 'FORBIDDEN',
  message: { key: 'failure.forbidden' },
};

const PASSWORD_CHANGE: Failure = {
  kind: 'forbidden',
  code: 'PASSWORD_CHANGE_REQUIRED',
  message: { text: 'rotate first' },
  detail: { key: 'failure.code.passwordChange' },
};

describe('the failure escalation policy', () => {
  it('leaves session decisions to the shell', () => {
    expect(shouldEscalate(UNREACHABLE)).toBe(true);
    expect(shouldEscalate(PASSWORD_CHANGE)).toBe(true);
    expect(shouldEscalate({ ...UNREACHABLE, kind: 'credentials' })).toBe(true);
    expect(shouldEscalate(FORBIDDEN)).toBe(false);
  });

  it('returns the first shell-level answer and ignores local ones', () => {
    expect(escalatedFailure([FORBIDDEN, UNREACHABLE, PASSWORD_CHANGE])).toBe(UNREACHABLE);
    expect(escalatedFailure([FORBIDDEN])).toBeNull();
    expect(escalatedFailure([null, undefined])).toBeNull();
  });
});
