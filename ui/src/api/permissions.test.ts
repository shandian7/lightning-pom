// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, describe, expect, it, vi } from 'vitest';
import { listMenus, readPermissions } from './permissions';

const PERMISSIONS = {
  userId: 'u-1',
  tenantId: 't-1',
  platformAdmin: false,
  roles: [{ id: 'r-1', slug: 'OWNER', nameKey: 'role.owner' }],
  actions: ['ASSET_READ'],
  menus: ['home'],
  buttons: ['asset.create'],
  scopes: { ASSET_READ: { kind: 'TENANT', self: false, ids: ['t-1'] } },
};

const MENU = {
  code: 'home',
  kind: 'PAGE',
  parentCode: null,
  route: '#/home',
  titleKey: 'nav.home',
  actionCode: null,
  orderNo: 1,
};

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('the effective-permission reads', () => {
  it('reads the caller snapshot and the menu catalog from their own routes', async () => {
    const calls: string[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url);
        const body = url === '/api/v1/me/permissions' ? PERMISSIONS : [MENU];
        return new Response(JSON.stringify(body), { status: 200 });
      }),
    );

    expect(await readPermissions()).toEqual(PERMISSIONS);
    expect(await listMenus()).toEqual([MENU]);
    expect(calls).toEqual(['/api/v1/me/permissions', '/api/v1/menus']);
  });

  it('reports a refused snapshot with its machine code', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          new Response(JSON.stringify({ error: '拒绝', code: 'FORBIDDEN' }), { status: 403 }),
      ),
    );

    expect(await readPermissions()).toMatchObject({ kind: 'forbidden', code: 'FORBIDDEN' });
    expect(await listMenus()).toMatchObject({ kind: 'forbidden', code: 'FORBIDDEN' });
  });

  it('reports a non-JSON permission document as unreachable', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => new Response('<html>', { status: 200 })),
    );

    expect(await readPermissions()).toMatchObject({ kind: 'unreachable' });
    expect(await listMenus()).toMatchObject({ kind: 'unreachable' });
  });
});
