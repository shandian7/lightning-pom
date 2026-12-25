// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Form } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  cancelCommandBatch,
  DEFAULT_PAGE_SIZE,
  dispatchCommandBatch,
  getCommandBatch,
  isFailure,
  listCommandBatches,
  listScripts,
  type Agent,
  type CommandBatchView,
  type Page,
  type ScriptView,
} from '../../api/api';
import { useReport, useReporter } from '../../components/FailureReporter';
import { useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { t } from '../../i18n/i18n';
import {
  INITIAL_DISPATCH_SNAPSHOT,
  buildBatchDispatch,
  dispatchSnapshot,
  type DispatchForm,
} from './batchModel';

/** The batch drawer's form, reads, polling and writes; the drawer renders the form and tables over this. */
export function useCommandBatch(open: boolean, agents: Agent[], onClose: () => void) {
  const onFailure = useReport('batch');
  const writeFailure = useLocalWriteFailure(useReporter(), 'batch-write');
  const [form] = Form.useForm<DispatchForm>();
  const watched = Form.useWatch([], form);
  const [savedSnapshot, setSavedSnapshot] = useState(INITIAL_DISPATCH_SNAPSHOT);
  const dirty = open && dispatchSnapshot(watched) !== savedSnapshot;
  const requestClose = useDirtyClose(dirty, onClose);
  const [scripts, setScripts] = useState<ScriptView[] | null>(null);
  const [batch, setBatch] = useState<CommandBatchView | null>(null);
  const batchIdRef = useRef<string | null>(null);
  batchIdRef.current = batch?.id ?? null;
  const [history, setHistory] = useState<Page<CommandBatchView> | null>(null);
  const [dispatching, setDispatching] = useState(false);
  const [cancelling, setCancelling] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);

  const reloadHistory = useCallback(
    async (current = 1, size = DEFAULT_PAGE_SIZE) => {
      const answer = await listCommandBatches(current, size);
      if (isFailure(answer)) {
        onFailure(answer);
        return false;
      }
      onFailure(null);
      setHistory(answer);
      return true;
    },
    [onFailure],
  );

  useEffect(() => {
    if (!open) {
      return;
    }
    form.resetFields();
    setSavedSnapshot(INITIAL_DISPATCH_SNAPSHOT);
    writeFailure.clear();
    setBatch(null);
    setNotice(null);
    void reloadHistory();
    void (async () => {
      const answer = await listScripts(1, 200);
      if (isFailure(answer)) {
        onFailure(answer);
        return;
      }
      onFailure(null);
      setScripts(answer.records);
    })();
  }, [form, open, reloadHistory, writeFailure.clear, onFailure]);

  // The running batch is polled, not streamed: the same one-second cadence the single-command result uses.
  const batchId = batch?.id ?? null;
  const batchStatus = batch?.status ?? null;
  useEffect(() => {
    if (!open || batchId === null || batchStatus !== 'RUNNING') {
      return;
    }
    let cancelled = false;
    let reading = false;
    let timer: number | null = null;
    const clearTimer = () => {
      if (timer !== null) {
        window.clearTimeout(timer);
        timer = null;
      }
    };
    const schedule = () => {
      if (!cancelled) {
        timer = window.setTimeout(() => {
          timer = null;
          void poll();
        }, 1_000);
      }
    };
    const poll = async () => {
      if (cancelled || reading || !open || document.visibilityState !== 'visible') {
        return;
      }
      reading = true;
      let retry = true;
      try {
        const answer = await getCommandBatch(batchId);
        if (cancelled || !open || batchIdRef.current !== batchId) {
          return;
        }
        if (answer === null || isFailure(answer)) {
          return;
        }
        setBatch(answer);
        retry = answer.status === 'RUNNING';
      } finally {
        reading = false;
        if (retry && !cancelled) {
          schedule();
        }
      }
    };
    const onVisibility = () => {
      if (document.visibilityState === 'visible') {
        clearTimer();
        if (!reading) {
          void poll();
        }
      } else {
        clearTimer();
      }
    };

    document.addEventListener('visibilitychange', onVisibility);
    schedule();
    return () => {
      cancelled = true;
      clearTimer();
      document.removeEventListener('visibilitychange', onVisibility);
    };
  }, [batchId, batchStatus, open]);

  const onDispatch = useCallback(
    async (values: DispatchForm) => {
      setDispatching(true);
      const answer = await dispatchCommandBatch(buildBatchDispatch(agents, values));
      setDispatching(false);
      if (isFailure(answer)) {
        writeFailure.note(answer);
        return;
      }
      writeFailure.note(null);
      setSavedSnapshot(dispatchSnapshot(values));
      const view = await getCommandBatch(answer.id);
      if (view === null || isFailure(view)) {
        if (view !== null) {
          writeFailure.note(view);
        }
        return;
      }
      setBatch(view);
      setNotice(t('batch.dispatched', { id: answer.id.slice(0, 8) }));
      void reloadHistory();
    },
    [agents, reloadHistory, writeFailure.note],
  );

  const onCancel = useCallback(async () => {
    if (batch === null) {
      return;
    }
    setCancelling(true);
    const answer = await cancelCommandBatch(batch.id);
    setCancelling(false);
    if (answer === null || isFailure(answer)) {
      if (answer !== null) {
        writeFailure.note(answer);
      }
      return;
    }
    writeFailure.note(null);
    setBatch(answer);
    setNotice(t('batch.cancelRequested'));
    void reloadHistory();
  }, [batch, reloadHistory, writeFailure.note]);

  const openBatch = useCallback(
    async (id: string) => {
      const answer = await getCommandBatch(id);
      if (answer === null || isFailure(answer)) {
        if (answer !== null) {
          onFailure(answer);
        }
        return;
      }
      onFailure(null);
      setBatch(answer);
    },
    [onFailure],
  );

  return {
    form,
    scripts,
    batch,
    history,
    dispatching,
    cancelling,
    notice,
    setNotice,
    writeFailure,
    requestClose,
    onDispatch,
    onCancel,
    openBatch,
    reloadHistory,
  };
}

export type CommandBatchModel = ReturnType<typeof useCommandBatch>;
