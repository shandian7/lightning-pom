// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { AssetView } from '../api/api';
import { SecretRefRows, recordToSecretRows, secretRowsToRecord } from './SecretRefRows';

const asset = {
  id: 'asset-1',
  name: 'deploy-key',
  host: 'git.example',
  port: 22,
  username: 'deploy',
  authType: 'PASSWORD',
  hostKeyFingerprint: null,
  remark: null,
  createdAtEpochMillis: 0,
  updatedAtEpochMillis: 0,
} as AssetView;

const labels = { title: 'Secrets', name: 'Name', asset: 'Asset', add: 'Add', remove: 'Remove' };

afterEach(cleanup);

describe('SecretRefRows', () => {
  it('shows the chosen asset by name and adds an empty row', () => {
    const onChange = vi.fn();
    render(
      <SecretRefRows
        value={[{ name: 'token', assetId: 'asset-1' }]}
        onChange={onChange}
        assets={[asset]}
        labels={labels}
      />,
    );

    expect(screen.getByDisplayValue('token')).toBeTruthy();
    expect(screen.getByText('deploy-key (git.example)')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: /Add/ }));
    expect(onChange).toHaveBeenCalledWith([
      { name: 'token', assetId: 'asset-1' },
      { name: '', assetId: '' },
    ]);
  });

  it('removes the row it owns', () => {
    const onChange = vi.fn();
    render(
      <SecretRefRows
        value={[{ name: 'token', assetId: 'asset-1' }]}
        onChange={onChange}
        assets={[asset]}
        labels={labels}
      />,
    );
    fireEvent.click(screen.getByRole('button', { name: 'Remove' }));
    expect(onChange).toHaveBeenCalledWith([]);
  });

  it('keeps the record shape for the wire boundary', () => {
    expect(recordToSecretRows({ token: 'asset-1' })).toEqual([
      { name: 'token', assetId: 'asset-1' },
    ]);
    expect(
      secretRowsToRecord([
        { name: ' token ', assetId: 'asset-1' },
        { name: '', assetId: '' },
      ]),
    ).toEqual({ token: 'asset-1' });
  });
});
