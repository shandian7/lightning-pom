// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { AlertRuleView } from '../../api/api';
export const RULE_TYPES = [
  'AGENT_STALE',
  'TRANSFER_STALLED',
  'TRANSFER_FAILED',
  'BUILD_FAILED',
  'RELEASE_FAILED_OR_PARTIAL',
  'AGENT_RESOURCE',
  'SERVICE_FAILED',
  'SERVICE_UNHEALTHY',
] as const;
export const SEVERITIES = ['INFO', 'WARNING', 'CRITICAL'] as const;
export type RuleValues = {
  name: string;
  type: string;
  severity: string;
  enabled: boolean;
  repeatMinutes: number;
  resolveAfterClean: number;
  notifyOnResolve: boolean;
  staleMinutes?: number;
  stalledMinutes?: number;
  windowMinutes?: number;
  failures?: number;
  cpuPercent?: number;
  memoryPercent?: number;
  diskPercent?: number;
  load1?: number;
  ownerUserIds: string[];
  channelIds: string[];
};
export function defaultValues(): RuleValues {
  return {
    name: '',
    type: 'AGENT_STALE',
    severity: 'WARNING',
    enabled: true,
    repeatMinutes: 60,
    resolveAfterClean: 2,
    notifyOnResolve: true,
    staleMinutes: 15,
    stalledMinutes: 30,
    windowMinutes: 60,
    failures: 1,
    cpuPercent: 80,
    memoryPercent: 85,
    diskPercent: 90,
    load1: 4,
    ownerUserIds: [],
    channelIds: [],
  };
}
export function storedValues(rule: AlertRuleView): RuleValues {
  return {
    ...defaultValues(),
    name: rule.name,
    type: rule.type,
    severity: rule.severity,
    enabled: rule.enabled,
    repeatMinutes: rule.repeatMinutes,
    resolveAfterClean: rule.resolveAfterClean,
    notifyOnResolve: rule.notifyOnResolve,
    staleMinutes: rule.params.staleMinutes,
    stalledMinutes: rule.params.stalledMinutes,
    windowMinutes: rule.params.windowMinutes,
    failures: rule.params.failures,
    cpuPercent: rule.params.cpuPercent,
    memoryPercent: rule.params.memoryPercent,
    diskPercent: rule.params.diskPercent,
    load1: rule.params.load1,
    ownerUserIds: rule.ownerUserIds,
    channelIds: rule.channelIds,
  };
}
/**
 * Only fields the current rule type can submit count; hidden defaults must not make an edit dirty.
 * The explicit order matters: antd registers watched keys in field-mount order, while the stored object
 * has another order, so comparing raw JSON would call every untouched edit dirty.
 */
export function submittedValues(values: Partial<RuleValues> | undefined): Partial<RuleValues> {
  const type = values?.type;
  const common: Partial<RuleValues> = {
    name: values?.name,
    type,
    severity: values?.severity,
    enabled: values?.enabled,
    repeatMinutes: values?.repeatMinutes,
    resolveAfterClean: values?.resolveAfterClean,
    notifyOnResolve: values?.notifyOnResolve,
    ownerUserIds: values?.ownerUserIds,
    channelIds: values?.channelIds,
  };
  if (type === 'AGENT_STALE') return { ...common, staleMinutes: values?.staleMinutes };
  if (type === 'TRANSFER_STALLED') return { ...common, stalledMinutes: values?.stalledMinutes };
  if (type === 'BUILD_FAILED') {
    return {
      ...common,
      windowMinutes: values?.windowMinutes,
      failures: values?.failures,
    };
  }
  if (type === 'AGENT_RESOURCE') {
    return {
      ...common,
      cpuPercent: values?.cpuPercent,
      memoryPercent: values?.memoryPercent,
      diskPercent: values?.diskPercent,
      load1: values?.load1,
    };
  }
  if (type === 'TRANSFER_FAILED' || type === 'RELEASE_FAILED_OR_PARTIAL') {
    return { ...common, windowMinutes: values?.windowMinutes };
  }
  return common;
}
