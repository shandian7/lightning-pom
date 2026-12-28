// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type {
  ConstantServiceView,
  ServiceProbeKind,
  ServiceRestartPolicy,
  ServiceRunMode,
} from '../../api/api';

export interface ServiceFormValues {
  name: string;
  runMode: ServiceRunMode;
  workingDirectory: string;
  mainClass?: string | undefined;
  jvmArgs?: string | undefined;
  args?: string | undefined;
  command?: string | undefined;
  scriptId?: string | undefined;
  restartPolicy: ServiceRestartPolicy;
  autoStart: boolean;
  logMaxBytes?: number | undefined;
  logKeepFiles?: number | undefined;
  probeKind: ServiceProbeKind;
  probePort?: number | undefined;
  probePath?: string | undefined;
  probeIntervalSeconds: number;
  probeFailureThreshold: number;
}

export function initialValues(service: ConstantServiceView | null): ServiceFormValues {
  if (service === null) {
    return {
      name: '',
      runMode: 'FILE',
      workingDirectory: '',
      restartPolicy: 'ON_FAILURE',
      autoStart: false,
      logMaxBytes: 10 * 1024 * 1024,
      logKeepFiles: 5,
      probeKind: 'NONE',
      probeIntervalSeconds: 30,
      probeFailureThreshold: 3,
    };
  }
  return {
    name: service.name,
    runMode: service.runMode,
    workingDirectory: service.workingDirectory,
    mainClass: service.mainClass ?? undefined,
    jvmArgs: service.jvmArgs ?? undefined,
    args: service.args ?? undefined,
    command: service.command ?? undefined,
    scriptId: service.scriptId ?? undefined,
    restartPolicy: service.restartPolicy,
    autoStart: service.autoStart,
    logMaxBytes: service.logMaxBytes,
    logKeepFiles: service.logKeepFiles,
    probeKind: service.probeKind,
    probePort: service.probePort ?? undefined,
    probePath: service.probePath ?? undefined,
    probeIntervalSeconds: service.probeIntervalSeconds,
    probeFailureThreshold: service.probeFailureThreshold,
  };
}

/** Hidden fields are not part of the write for the selected mode/probe, so they must not count as dirty. */
export function sameDraft(draft: Partial<ServiceFormValues>, initial: ServiceFormValues): boolean {
  const keys: (keyof ServiceFormValues)[] = [
    'name',
    'runMode',
    'workingDirectory',
    'restartPolicy',
    'autoStart',
    'logMaxBytes',
    'logKeepFiles',
    'probeKind',
    'probeIntervalSeconds',
    'probeFailureThreshold',
  ];
  if (draft.runMode === 'JAR') {
    keys.push('mainClass', 'jvmArgs', 'args');
  } else if (draft.runMode === 'FILE' || draft.runMode === 'SCRIPT') {
    keys.push('command');
  }
  if (draft.runMode === 'SCRIPT') {
    keys.push('scriptId');
  }
  if (draft.probeKind !== 'NONE') {
    keys.push('probePort');
    if (draft.probeKind === 'HTTP') {
      keys.push('probePath');
    }
  }
  return keys.every((key) => (draft[key] ?? '') === (initial[key] ?? ''));
}
