// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen } from '@testing-library/react';
import { App as AntApp } from 'antd';
import { afterEach, describe, expect, it } from 'vitest';
import type { AuditEntry } from '../../api/api';
import { IpSourceCell, locationLabel } from './IpSource';

function entry(patch: Partial<AuditEntry>): AuditEntry {
  return {
    id: 'a-1',
    seq: 1,
    tenant: 't-1',
    actor: 'operator',
    action: 'system.geo.import',
    target: 'ip_geo/default',
    detail: '',
    service: 'audit-service',
    occurredAtEpochMillis: 1,
    hash: 'h',
    prevHash: 'p',
    sourceIp: null,
    ipScope: 'NONE',
    ipLocation: null,
    ...patch,
  } as AuditEntry;
}

afterEach(() => {
  cleanup();
});

/** The label is the operator's risk reading of one audit row; each class must say its own thing. */
describe('the recorded address label', () => {
  it('says when nothing was recorded', () => {
    expect(locationLabel(entry({ sourceIp: null, ipScope: 'NONE' }))).toBe('—');
    expect(locationLabel(entry({ sourceIp: '', ipScope: 'NONE' }))).toBe('—');
  });

  it('distinguishes loopback from a private range', () => {
    expect(locationLabel(entry({ sourceIp: '127.0.0.1', ipScope: 'LOCAL' }))).toBe('本地');
    expect(locationLabel(entry({ sourceIp: '10.0.0.5', ipScope: 'PRIVATE' }))).toBe('内网');
  });

  it('prefers the dataset label and falls back to unknown rather than blank', () => {
    expect(
      locationLabel(entry({ sourceIp: '203.0.113.9', ipScope: 'PUBLIC', ipLocation: '浙江' })),
    ).toBe('浙江');
    expect(
      locationLabel(entry({ sourceIp: '203.0.113.9', ipScope: 'PUBLIC', ipLocation: '  ' })),
    ).toBe('未知');
    expect(
      locationLabel(entry({ sourceIp: '203.0.113.9', ipScope: 'PUBLIC', ipLocation: null })),
    ).toBe('未知');
  });
});

describe('the address cell', () => {
  it('renders nothing but the placeholder when no address was recorded', () => {
    render(
      <AntApp>
        <IpSourceCell entry={entry({ sourceIp: null })} />
      </AntApp>,
    );
    expect(screen.getByText('—')).toBeTruthy();
  });

  it('shows the address beside its place label', () => {
    render(
      <AntApp>
        <IpSourceCell
          entry={entry({ sourceIp: '203.0.113.9', ipScope: 'PUBLIC', ipLocation: '浙江' })}
        />
      </AntApp>,
    );
    expect(screen.getByText('203.0.113.9')).toBeTruthy();
    expect(screen.getByText('浙江')).toBeTruthy();
  });

  it('keeps an unmatched public address visibly unknown', () => {
    render(
      <AntApp>
        <IpSourceCell
          entry={entry({ sourceIp: '203.0.113.9', ipScope: 'PUBLIC', ipLocation: null })}
        />
      </AntApp>,
    );
    expect(screen.getByText('未知')).toBeTruthy();
  });
});
