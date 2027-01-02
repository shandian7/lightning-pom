// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { MonitorKind } from '../../api/api';
import { t } from '../../i18n/i18n';

export const MONITOR_KINDS: MonitorKind[] = [
  'HTTP',
  'SSL',
  'PORT',
  'NODE_THRESHOLD',
  'SERVICE_STATUS',
];

/** The editable values one monitor editor submit produces, matching the API body. */
export interface MonitorFormValues {
  name: string;
  kind: MonitorKind;
  target: string;
  metric?: string;
  threshold?: number | null;
  intervalMinutes: number;
  repeatMinutes: number;
  enabled: boolean;
  channelIds: string[];
}

export function statusTone(status: string): 'success' | 'error' | 'default' {
  if (status === 'UP') {
    return 'success';
  }
  return status === 'DOWN' ? 'error' : 'default';
}

export function statusLabel(status: string): string {
  if (status === 'UP') {
    return t('alerts.monitor.status.UP');
  }
  if (status === 'DOWN') {
    return t('alerts.monitor.status.DOWN');
  }
  return t('alerts.monitor.status.UNKNOWN');
}

export function kindLabel(kind: string): string {
  return t(`alerts.monitor.kind.${kind as MonitorKind}`);
}

export function targetHint(kind: MonitorKind): string {
  return t(`alerts.monitor.targetHint.${kind}`);
}

export function sendStatusTone(status: string): 'success' | 'processing' | 'error' {
  if (status === 'SENT') {
    return 'success';
  }
  return status === 'PENDING' ? 'processing' : 'error';
}
