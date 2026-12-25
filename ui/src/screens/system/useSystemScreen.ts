// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { App as AntApp, Form } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import {
  createBackup,
  createCertificate,
  deleteBackup,
  deleteCertificate,
  isFailure,
  listBackups,
  listCertificates,
  restoreBackup,
  systemConfig,
  systemInfo,
  updateSystemConfig,
  type Failure,
  type SystemBackup,
  type SystemCertificate,
  type SystemInfo,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { t } from '../../i18n/i18n';
import { failureOf, type LoadKey } from './systemModel';

/** The system screen's reads, forms and writes; the view arranges the tab panes and the certificate drawer. */
export function useSystemScreen() {
  const { modal } = AntApp.useApp();
  const onFailure = useReport('system');
  const [info, setInfo] = useState<SystemInfo | null>(null);
  const [config, setConfig] = useState<Record<string, string>>({});
  const [backups, setBackups] = useState<SystemBackup[] | null>(null);
  const [certificates, setCertificates] = useState<SystemCertificate[] | null>(null);
  const [loadFailures, setLoadFailures] = useState<Partial<Record<LoadKey, Failure>>>({});
  const [busy, setBusy] = useState(false);
  const [certOpen, setCertOpen] = useState(false);
  const [configForm] = Form.useForm();
  const [certForm] = Form.useForm();

  const load = useCallback(async () => {
    const [i, c, b, certs] = await Promise.allSettled([
      systemInfo(),
      systemConfig(),
      listBackups(),
      listCertificates(),
    ]);
    const failures: Partial<Record<LoadKey, Failure>> = {};
    if (i.status === 'fulfilled' && !isFailure(i.value)) {
      setInfo(i.value);
    } else {
      failures.info = failureOf(i);
    }
    if (c.status === 'fulfilled' && !isFailure(c.value)) {
      setConfig(c.value);
      configForm.setFieldsValue(c.value);
    } else {
      failures.config = failureOf(c);
    }
    if (b.status === 'fulfilled' && !isFailure(b.value)) {
      setBackups(b.value);
    } else {
      failures.backups = failureOf(b);
    }
    if (certs.status === 'fulfilled' && !isFailure(certs.value)) {
      setCertificates(certs.value);
    } else {
      failures.certificates = failureOf(certs);
    }
    setLoadFailures(failures);
    if (Object.keys(failures).length === 0) {
      onFailure(null);
    }
  }, [configForm, onFailure]);

  const dismissLoadFailure = useCallback((key: LoadKey) => {
    setLoadFailures((current) => {
      if (!(key in current)) {
        return current;
      }
      const next = { ...current };
      delete next[key];
      return next;
    });
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const backup = useCallback(
    async (row: SystemBackup) => {
      setBusy(true);
      const answer = await deleteBackup(row.id);
      setBusy(false);
      if (answer !== true) {
        onFailure(answer);
        return;
      }
      void load();
    },
    [load, onFailure],
  );

  const restore = useCallback(
    async (row: SystemBackup) => {
      setBusy(true);
      const answer = await restoreBackup(row.id);
      setBusy(false);
      if (isFailure(answer)) {
        onFailure(answer);
        return;
      }
      onFailure(null);
      modal.info({ title: t('system.restoreStaged'), content: t('system.restartRequired') });
      void load();
    },
    [load, onFailure, modal.info],
  );

  const create = useCallback(async () => {
    setBusy(true);
    const answer = await createBackup(t('system.manualNote'));
    setBusy(false);
    if (isFailure(answer)) {
      onFailure(answer);
      return;
    }
    onFailure(null);
    void load();
  }, [load, onFailure]);

  const cert = useCallback(async () => {
    const values = await certForm.validateFields();
    setBusy(true);
    const answer = await createCertificate(values);
    setBusy(false);
    if (isFailure(answer)) {
      onFailure(answer);
      return;
    }
    onFailure(null);
    setCertOpen(false);
    certForm.resetFields();
    void load();
  }, [certForm, load, onFailure]);

  const removeCert = useCallback(
    async (row: SystemCertificate) => {
      setBusy(true);
      const answer = await deleteCertificate(row.id);
      setBusy(false);
      if (answer !== true) {
        onFailure(answer);
        return;
      }
      void load();
    },
    [load, onFailure],
  );

  const saveConfig = useCallback(async () => {
    const values = await configForm.validateFields();
    setBusy(true);
    const answer = await updateSystemConfig(values as Record<string, string>);
    setBusy(false);
    if (isFailure(answer)) {
      onFailure(answer);
      return;
    }
    onFailure(null);
    void load();
  }, [configForm, load, onFailure]);

  return {
    info,
    config,
    backups,
    certificates,
    loadFailures,
    busy,
    certOpen,
    setCertOpen,
    configForm,
    certForm,
    load,
    dismissLoadFailure,
    backup,
    restore,
    create,
    cert,
    removeCert,
    saveConfig,
  };
}

export type SystemScreenModel = ReturnType<typeof useSystemScreen>;
