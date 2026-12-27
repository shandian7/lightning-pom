// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { MessageKey } from '../i18n/i18n';

/**
 * The reserved single-tenant id, kept in step with `TenantId.STANDALONE` on the server. It is a protocol
 * constant, not data: every deployment has exactly this one "own tenant", and its display name is the same
 * in every place it appears - the sign-in card's standalone entry, the rail's switcher and the tenant table.
 */
export const STANDALONE_TENANT_ID = '00000000-0000-0000-0000-000000000001';

/** One display name for any tenant row, wherever it is listed. A stored name wins; the reserved id gets the
 *  standalone wording; anything else unnamed keeps the honest "unnamed" fallback. */
export function tenantDisplayName(
  tenant: { tenant: string; displayName?: string | null | undefined },
  t: (key: MessageKey) => string,
): string {
  const stored = tenant.displayName?.trim();
  if (stored !== undefined && stored !== '') {
    return stored;
  }
  return tenant.tenant === STANDALONE_TENANT_ID
    ? t('signIn.tenantStandalone')
    : t('org.tenant.unnamed');
}
