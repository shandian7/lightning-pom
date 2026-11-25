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
