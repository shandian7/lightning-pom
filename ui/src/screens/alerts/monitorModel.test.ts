// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { describe, expect, it } from 'vitest';
import {
  MONITOR_KINDS,
  kindLabel,
  sendStatusTone,
  statusLabel,
  statusTone,
  targetHint,
} from './monitorModel';

/** The five kinds and their labels are the console's whole vocabulary for a monitor; a rename should fail here. */
describe('the monitor vocabulary', () => {
  it('lists exactly the five shipped kinds', () => {
    expect(MONITOR_KINDS).toEqual(['HTTP', 'SSL', 'PORT', 'NODE_THRESHOLD', 'SERVICE_STATUS']);
  });

  it('labels every kind through the catalog', () => {
    for (const kind of MONITOR_KINDS) {
      expect(kindLabel(kind).length).toBeGreaterThan(0);
      expect(targetHint(kind).length).toBeGreaterThan(0);
    }
  });

  it('names the three run states with a tone each', () => {
    expect(statusLabel('UP')).toBe('正常');
    expect(statusLabel('DOWN')).toBe('异常');
    expect(statusLabel('UNKNOWN')).toBe('未检测');
    expect(statusTone('UP')).toBe('success');
    expect(statusTone('DOWN')).toBe('error');
    expect(statusTone('UNKNOWN')).toBe('default');
  });

  it('tones the notification outcomes', () => {
    expect(sendStatusTone('SENT')).toBe('success');
    expect(sendStatusTone('PENDING')).toBe('processing');
    expect(sendStatusTone('DEAD')).toBe('error');
  });
});
