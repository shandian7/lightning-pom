// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { scrollToTop } from '../utils/scroll';
import { scriptDraftDirty, scriptKindRows } from './scripts/scriptListHelpers';
import { scriptsLibraryColumns } from './scripts/scriptsLibraryColumns';
import { Card, Drawer, Form } from 'antd';
import { useCallback, useMemo, useState } from 'react';
import { LocalWriteFailure, useLocalWriteFailure } from '../components/LocalWriteFailure';
import { useDirtyClose } from '../hooks/useDirtyClose';
import {
  DEFAULT_PAGE_SIZE,
  createScript,
  isScriptFailure,
  listScripts,
  type Failure,
  type ScriptView,
  type Page,
} from '../api/api';
import { useReport, useReporter } from '../components/FailureReporter';
import { escalatedFailure } from '../components/failurePolicy';
import { t, localeTag } from '../i18n/i18n';
import { useHashRoute } from '../hooks/useHashRoute';
import { useLiveRefresh } from '../hooks/useLiveRefresh';
import { ScriptDetail, scriptSectionOf } from './scripts/ScriptDetail';
import { ScriptLibraryCard } from './scripts/ScriptLibraryCard';
import { ScreenHead } from '../components/ScreenHead';
import { ScriptForm, type ScriptFormValues } from './scripts/ScriptForm';
import { PieChart } from '../components/charts/HomeCharts';

/**
 * The script library: the tenant's stored scripts, and the door into one script's own page.
 *
 * <p>The body is rendered exactly as stored. Placeholders stay visible until a run, because the text an
 * operator reviewed is the text the library keeps - expansion happens on the control plane and only for
 * that one dispatch. Secrets are referenced by asset id and never have a field to come back through.
 *
 * <p>The row's job is to open the object page (`#/scripts/<id>/<section>`); the run form, the history and
 * the triggers live on that page rather than in row buttons and drawers.
 */
export function ScriptsScreen() {
  const report = useReporter();
  const onListFailure = useReport('script-list');
  const writeFailure = useLocalWriteFailure(report, 'script-write');
  const { segments, navigate } = useHashRoute('scripts');
  // localeTag() is module-level and its function identity never changes, so it cannot be the dependency;
  // the value it returns is what the memo must recompute on.
  const locale = localeTag();

  const [scripts, setScripts] = useState<Page<ScriptView> | null>(null);
  const [readFailures, setReadFailures] = useState<{ list?: Failure }>({});
  const [loading, setLoading] = useState(true);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [creating, setCreating] = useState(false);
  const [listEpoch, setListEpoch] = useState(0);
  const [form] = Form.useForm<ScriptFormValues>();
  const draft = Form.useWatch([], form) as Partial<ScriptFormValues> | undefined;
  const dirty = scriptDraftDirty(creating, draft);
  const [pageNo, setPageNo] = useState(1);
  const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listScripts(pageNo, pageSize);
    const failures: { list?: Failure } = {};
    if (isScriptFailure(answer)) {
      failures.list = answer;
    } else {
      setScripts(answer);
    }
    setReadFailures(failures);
    // A refused list stays beside the table; only a shell decision (sign-out, reconnect, rotation) travels.
    onListFailure(escalatedFailure(Object.values(failures)));
    setLoading(false);
    return !isScriptFailure(answer);
  }, [onListFailure, pageNo, pageSize, listEpoch]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reload, {
    subject: `${pageNo}:${pageSize}:${listEpoch}`,
  });

  const openCreate = useCallback(() => {
    writeFailure.clear();
    form.resetFields();
    form.setFieldsValue({ kind: 'SHELL' });
    setCreating(true);
  }, [form, writeFailure.clear]);

  const closeCreate = useCallback(() => {
    writeFailure.clear();
    form.resetFields();
    setCreating(false);
  }, [form, writeFailure.clear]);

  const requestClose = useDirtyClose(dirty, closeCreate);

  const onSave = useCallback(
    async (values: ScriptFormValues) => {
      setBusy(true);
      const answer = await createScript({
        name: values.name,
        description: values.description ?? '',
        body: values.body,
        kind: values.kind,
        defaultArgs: values.defaultArgs ?? '',
      });
      setBusy(false);
      if (isScriptFailure(answer)) {
        writeFailure.note(answer);
        // The list is re-read so the operator can see what landed; the drawer stays open so the text
        // they typed is not lost to a conflict they did not cause.
        void refresh();
        return;
      }
      writeFailure.note(null);
      setNotice(t('scripts.created', { name: answer.name }));
      closeCreate();
      setListEpoch((value) => value + 1);
      void refresh();
    },
    [closeCreate, refresh, writeFailure.note],
  );

  const columns = useMemo(() => scriptsLibraryColumns({ locale, navigate }), [locale, navigate]);

  const kindRows = useMemo(() => scriptKindRows(scripts), [scripts]);

  const detailId = segments[1] ?? null;
  if (detailId !== null) {
    const initialScript = scripts?.records.find((script) => script.id === detailId) ?? null;
    return (
      <>
        <ScreenHead code="shell.code.scripts" title="nav.scripts" />
        <ScriptDetail
          scriptId={detailId}
          initialScript={initialScript}
          section={scriptSectionOf(segments[2])}
          autoOpenRunId={segments[2] === 'history' ? (segments[3] ?? null) : null}
          onOpenRun={(runId) => navigate(`${detailId}/history/${runId}`, true)}
          onCloseRun={() => navigate(`${detailId}/history`, true)}
          onSection={(next) => {
            navigate(`${detailId}/${next}`, true);
            scrollToTop();
          }}
          onBack={() => {
            setListEpoch((value) => value + 1);
            navigate('');
            scrollToTop();
          }}
          onListChanged={() => {
            setListEpoch((value) => value + 1);
            void refresh();
          }}
        />
      </>
    );
  }

  return (
    <>
      <ScreenHead code="shell.code.scripts" title="nav.scripts" />
      <Card title={t('scripts.charts.title')}>
        <PieChart rows={kindRows} ariaLabel={t('scripts.charts.kind')} height={220} />
      </Card>

      <ScriptLibraryCard
        scripts={scripts}
        loading={loading}
        lastReadAt={lastReadAt}
        stale={stale}
        notice={notice}
        onDismissNotice={() => setNotice(null)}
        readFailure={readFailures.list}
        columns={columns}
        onRefresh={() => void refresh()}
        onCreate={openCreate}
        onPageChange={(current, size) => {
          setPageNo(current);
          setPageSize(size);
        }}
      />
      <Drawer title={t('scripts.create')} open={creating} size={560} onClose={requestClose}>
        <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
        <ScriptForm
          form={form}
          busy={busy}
          submitLabel={t('scripts.save')}
          onFinish={(values) => void onSave(values)}
          onCancel={requestClose}
        />
      </Drawer>
    </>
  );
}
