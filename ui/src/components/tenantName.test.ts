// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { describe, expect, it, vi } from 'vitest';
import { STANDALONE_TENANT_ID, tenantDisplayName } from './tenantName';

const t = vi.fn((key: string) => key);

describe('the one display name for a tenant row', () => {
  it('prefers the stored name wherever the row appears', () => {
    expect(tenantDisplayName({ tenant: STANDALONE_TENANT_ID, displayName: 'Acme' }, t)).toBe(
      'Acme',
    );
  });

  it('calls the reserved standalone id by its deployment name, not "unnamed"', () => {
    expect(tenantDisplayName({ tenant: STANDALONE_TENANT_ID, displayName: null }, t)).toBe(
      'signIn.tenantStandalone',
    );
  });

  it('keeps the honest fallback for an unnamed non-reserved tenant', () => {
    expect(tenantDisplayName({ tenant: 't-2', displayName: undefined }, t)).toBe(
      'org.tenant.unnamed',
    );
  });
});
