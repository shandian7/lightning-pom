// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { describe, expect, it } from 'vitest';
import { terminalExitKey } from './terminalExit';

describe('terminalExitKey', () => {
  it('keeps policy and timeout reasons distinct', () => {
    expect(terminalExitKey('timeout')).toBe('terminal.timeout');
    expect(terminalExitKey('tenant_suspended')).toBe('terminal.tenantSuspended');
    expect(terminalExitKey('revoked')).toBe('terminal.revoked');
  });

  it('falls back to the remote exit code for ordinary and unknown exits', () => {
    expect(terminalExitKey('exit')).toBe('terminal.exit');
    expect(terminalExitKey(undefined)).toBe('terminal.exit');
    expect(terminalExitKey('future-reason')).toBe('terminal.exit');
  });
});
