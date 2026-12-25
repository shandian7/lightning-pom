// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { LoginTenant } from '../../api/api';
import { t } from '../../i18n/i18n';

export type SignInOutcome = 'signedIn' | 'mfa' | 'failed';

/**
 * The offered choices are the server's - configured directory plus the reserved standalone entry. Names
 * arrive ready for display except on that reserved entry, which carries none so each locale can render it
 * its own way; a remembered last-use value is only a preselect, never a manufactured option.
 */
export type TenantChoice = LoginTenant & { displayName: string };

/** The pre-sign-in link may name its tenant directly (?tenant=<id>). Only the UUID shape is accepted -
 *  membership is still proved by the login call itself, so this is a preselect and never an admission. */
export function tenantFromQuery(): string | null {
  if (typeof window === 'undefined') return null;
  const candidate = new URLSearchParams(window.location.search).get('tenant')?.trim();
  if (!candidate) return null;
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(candidate)
    ? candidate
    : null;
}

export function loginTenantChoices(configured: LoginTenant[]): TenantChoice[] {
  return configured.map((tenant) => ({
    ...tenant,
    displayName: tenant.displayName?.trim()
      ? tenant.displayName
      : tenant.standalone
        ? t('signIn.tenantStandalone')
        : `${tenant.tenant.slice(0, 8)}…`,
  }));
}
