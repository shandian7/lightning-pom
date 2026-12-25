// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import type { Failure, PermissionView } from '../api/api';
import { Can, PermissionProvider, usePermissions } from './PermissionProvider';

const snapshot: PermissionView = {
  userId: 'u-1',
  tenantId: 't-1',
  platformAdmin: false,
  roles: [],
  actions: ['READ_SCRIPTS'],
  menus: ['scripts', 'me'],
  buttons: ['scripts.create'],
  scopes: {},
};

function Probe() {
  const permissions = usePermissions();
  return (
    <div>
      <span data-testid="scripts">{String(permissions.canMenu('scripts'))}</span>
      <span data-testid="builds">{String(permissions.canMenu('builds'))}</span>
      <span data-testid="action">{String(permissions.can('READ_SCRIPTS'))}</span>
      <span data-testid="missing-action">{String(permissions.can('MANAGE_SCRIPTS'))}</span>
      <button type="button" onClick={() => void permissions.reload()}>
        reload
      </button>
      <Can button="scripts.create">
        <button type="button">create</button>
      </Can>
      <Can button="builds.create">
        <button type="button">run</button>
      </Can>
    </div>
  );
}

const failing = async (): Promise<Failure> => ({
  kind: 'forbidden',
  code: null,
  message: { key: 'permission.unavailable' },
});

afterEach(cleanup);

describe('the permission snapshot', () => {
  it('hides a page and a button the snapshot does not grant', async () => {
    render(
      <PermissionProvider tenant="t-1" loader={async () => snapshot}>
        <Probe />
      </PermissionProvider>,
    );

    await waitFor(() => expect(screen.getByTestId('scripts').textContent).toBe('true'));
    expect(screen.getByTestId('builds').textContent).toBe('false');
    expect(screen.getByText('create')).toBeTruthy();
    expect(screen.queryByText('run')).toBeNull();
    // The action gate is a third door, and it answers from the same snapshot.
    expect(screen.getByTestId('action').textContent).toBe('true');
    expect(screen.getByTestId('missing-action').textContent).toBe('false');
  });

  it('re-reads the snapshot when the operator reloads it', async () => {
    let calls = 0;
    render(
      <PermissionProvider
        tenant="t-1"
        loader={async () => {
          calls += 1;
          return snapshot;
        }}
      >
        <Probe />
      </PermissionProvider>,
    );

    await waitFor(() => expect(screen.getByTestId('scripts').textContent).toBe('true'));
    expect(calls).toBe(1);
    fireEvent.click(screen.getByRole('button', { name: 'reload' }));
    await waitFor(() => expect(calls).toBe(2));
  });

  it('re-reads the snapshot when the tenant changes', async () => {
    let calls = 0;
    // One stable loader reference: an inline closure would change identity on every render and retrigger
    // the read by itself, so the case would pass even if the tenant dependency were dropped.
    const loader = async () => {
      calls += 1;
      return snapshot;
    };
    const { rerender } = render(
      <PermissionProvider tenant="t-1" loader={loader}>
        <Probe />
      </PermissionProvider>,
    );

    await waitFor(() => expect(screen.getByTestId('scripts').textContent).toBe('true'));
    expect(calls).toBe(1);
    rerender(
      <PermissionProvider tenant="t-2" loader={loader}>
        <Probe />
      </PermissionProvider>,
    );
    await waitFor(() => expect(calls).toBe(2));
  });

  it('denies every gate when the snapshot cannot be read', async () => {
    render(
      <PermissionProvider tenant="t-1" loader={failing}>
        <Probe />
      </PermissionProvider>,
    );

    await waitFor(() => expect(screen.getByTestId('builds').textContent).toBe('false'));
    expect(screen.getByTestId('scripts').textContent).toBe('false');
    expect(screen.queryByText('run')).toBeNull();
    expect(screen.queryByText('create')).toBeNull();
  });
});
