// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { MessageKey } from '../../i18n/i18n';

export function terminalExitKey(reason: string | undefined): MessageKey {
  if (reason === 'timeout') {
    return 'terminal.timeout';
  }
  if (reason === 'tenant_suspended') {
    return 'terminal.tenantSuspended';
  }
  if (reason === 'revoked') {
    return 'terminal.revoked';
  }
  return 'terminal.exit';
}
