// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useRef, useState } from 'react';
import {
  clearServiceLogs,
  createService,
  deleteService,
  isFailure,
  listServices,
  readServiceLogs,
  updateService,
  type Agent,
  type ConstantServiceView,
  type Failure,
  type Page,
  type ServiceLogView,
  type ServiceWrite,
} from '../../api/api';
import { useReport, useReporter } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLocalWriteFailure } from '../../components/LocalWriteFailure';
import type { ServiceFormValues } from './ServiceFormDrawer';

/** The constant-service card's reads, lifecycle writes, delete/clear confirmations and log modal state. */
export function useServiceCard(agent: Agent) {
  const onReadFailure = useReport('agent-services');
  // Immediate lifecycle/delete writes use the shell slot; the edit drawer owns its own refusal so its
  // fields stay visible beside the error.
  const onWriteFailure = useReport('agent-services-write');
  const editWrite = useLocalWriteFailure(useReporter(), 'agent-service-edit');
  const [page, setPage] = useState<Page<ConstantServiceView> | null>(null);
  const [readFailures, setReadFailures] = useState<{ list?: Failure; logs?: Failure }>({});
  const readFailuresRef = useRef<{ list?: Failure; logs?: Failure }>({});
  const noteReadFailure = useCallback(
    (key: 'list' | 'logs', failure: Failure | null) => {
      const next = { ...readFailuresRef.current };
      if (failure === null) {
        delete next[key];
      } else {
        next[key] = failure;
      }
      readFailuresRef.current = next;
      setReadFailures(next);
      onReadFailure(escalatedFailure(Object.values(next)));
    },
    [onReadFailure],
  );
  const [loading, setLoading] = useState(true);
  const [busyId, setBusyId] = useState<string | null>(null);
  const [editing, setEditing] = useState<ConstantServiceView | 'new' | null>(null);
  const [deleting, setDeleting] = useState<ConstantServiceView | null>(null);
  const [confirmName, setConfirmName] = useState('');
  const [logs, setLogs] = useState<{ service: ConstantServiceView; view: ServiceLogView } | null>(
    null,
  );
  const [logsLoading, setLogsLoading] = useState(false);
  // The row whose log read failed, so the inline retry re-opens that same service.
  const logsTarget = useRef<ConstantServiceView | null>(null);
  const [clearing, setClearing] = useState<ConstantServiceView | null>(null);
  const [clearConfirm, setClearConfirm] = useState('');

  const load = useCallback(async () => {
    setLoading(true);
    const answer = await listServices(1, 200);
    setLoading(false);
    if (isFailure(answer)) {
      noteReadFailure('list', answer);
      return;
    }
    noteReadFailure('list', null);
    setPage(answer);
  }, [noteReadFailure]);

  useEffect(() => {
    void load();
  }, [load]);

  const services = (page?.records ?? []).filter((service) => service.agentId === agent.id);

  const run = useCallback(
    async (service: ConstantServiceView, action: () => Promise<true | Failure>) => {
      setBusyId(service.id);
      const answer = await action();
      setBusyId(null);
      if (typeof answer !== 'boolean') {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      await load();
    },
    [onWriteFailure, load],
  );

  const save = async (values: ServiceFormValues) => {
    // The drawer cannot submit without a target: it opens either on 'new' or on a row.
    if (editing === null) {
      return false;
    }
    const body: ServiceWrite = {
      agentId: agent.id,
      name: values.name,
      runMode: values.runMode,
      workingDirectory: values.workingDirectory,
      restartPolicy: values.restartPolicy,
      autoStart: values.autoStart,
      ...(values.logMaxBytes === undefined ? {} : { logMaxBytes: values.logMaxBytes }),
      ...(values.logKeepFiles === undefined ? {} : { logKeepFiles: values.logKeepFiles }),
      probeKind: values.probeKind,
      ...(values.probeKind !== 'NONE' && values.probePort !== undefined
        ? { probePort: values.probePort }
        : {}),
      ...(values.probeKind === 'HTTP' && values.probePath !== undefined
        ? { probePath: values.probePath }
        : {}),
      probeIntervalSeconds: values.probeIntervalSeconds,
      probeFailureThreshold: values.probeFailureThreshold,
      ...(values.runMode === 'JAR'
        ? {
            ...(values.mainClass === undefined ? {} : { mainClass: values.mainClass }),
            ...(values.jvmArgs === undefined ? {} : { jvmArgs: values.jvmArgs }),
            ...(values.args === undefined ? {} : { args: values.args }),
          }
        : {}),
      ...(values.runMode === 'FILE' && values.command !== undefined
        ? { command: values.command }
        : {}),
      ...(values.runMode === 'SCRIPT'
        ? {
            ...(values.scriptId === undefined ? {} : { scriptId: values.scriptId }),
            ...(values.command === undefined ? {} : { command: values.command }),
          }
        : {}),
    };
    const answer =
      editing === 'new' ? await createService(body) : await updateService(editing.id, body);
    if (isFailure(answer)) {
      editWrite.note(answer);
      return false;
    }
    editWrite.note(null);
    setEditing(null);
    await load();
    return true;
  };

  const openLogs = useCallback(
    async (service: ConstantServiceView) => {
      logsTarget.current = service;
      setLogsLoading(true);
      const answer = await readServiceLogs(service.id, 200);
      setLogsLoading(false);
      if (isFailure(answer)) {
        noteReadFailure('logs', answer);
        return;
      }
      noteReadFailure('logs', null);
      setLogs({ service, view: answer });
    },
    [noteReadFailure],
  );

  const confirmDelete = async () => {
    if (deleting === null) {
      return;
    }
    setBusyId(deleting.id);
    const answer = await deleteService(deleting.id, confirmName);
    setBusyId(null);
    if (typeof answer !== 'boolean') {
      onWriteFailure(answer);
      return;
    }
    setDeleting(null);
    setConfirmName('');
    await load();
  };

  const confirmClear = async () => {
    if (clearing === null) {
      return;
    }
    const answer = await clearServiceLogs(clearing.id, clearConfirm);
    if (typeof answer !== 'boolean') {
      onWriteFailure(answer);
      return;
    }
    setClearing(null);
    setClearConfirm('');
  };

  return {
    services,
    readFailures,
    loading,
    busyId,
    editing,
    setEditing,
    deleting,
    setDeleting,
    confirmName,
    setConfirmName,
    logs,
    setLogs,
    logsLoading,
    logsTarget,
    clearing,
    setClearing,
    clearConfirm,
    setClearConfirm,
    editWrite,
    load,
    run,
    save,
    openLogs,
    confirmDelete,
    confirmClear,
  };
}

export type ServiceCardModel = ReturnType<typeof useServiceCard>;
