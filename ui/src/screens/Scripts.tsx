import { CodeOutlined, ReloadOutlined } from '@ant-design/icons';
import { scrollToTop } from '../utils/scroll';
import { Alert, Button, Card, Drawer, Flex, Form, Space, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useMemo, useState } from 'react';
import { ReadableTable } from '../components/ReadableTable';
import { EnumTag } from '../components/EnumTag';
import { IdentifierText } from '../components/IdentifierText';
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
import { when } from '../utils/time';
import { PageBar } from '../components/PageBar';
import type { Reporter } from '../components/FailureAlert';
import { InlineFailures } from '../components/InlineFailures';
import { escalatedFailure } from '../components/failurePolicy';
import { t, localeTag } from '../i18n/i18n';
import { Can } from '../permissions/PermissionProvider';
import { useHashRoute } from '../hooks/useHashRoute';
import { ReadStamp, useLiveRefresh } from '../hooks/useLiveRefresh';
import { BODY_STYLE } from './scripts/constants';
import { ScriptDetail, scriptSectionOf } from './scripts/ScriptDetail';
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
export function ScriptsScreen(props: { report: Reporter }) {
  const onListFailure = props.report('script-list');
  const writeFailure = useLocalWriteFailure(props.report, 'script-write');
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
  const dirty =
    creating &&
    (draft?.kind === 'ARGV' ||
      ['name', 'description', 'body', 'defaultArgs'].some((key) => {
        const value = draft?.[key as keyof ScriptFormValues];
        return typeof value === 'string' && value.length > 0;
      }));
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

  const columns: TableProps<ScriptView>['columns'] = useMemo(
    () => [
      { title: t('common.name'), dataIndex: 'name', key: 'name', width: 200 },
      {
        title: t('scripts.kind'),
        dataIndex: 'kind',
        key: 'kind',
        width: 110,
        render: (value: ScriptView['kind']) => <EnumTag domain="scriptKind" value={value} />,
      },
      {
        title: t('scripts.description'),
        dataIndex: 'description',
        key: 'description',
        render: (value: string) => (value.length > 0 ? value : '—'),
      },
      {
        title: t('scripts.updatedAt'),
        dataIndex: 'updatedAtEpochMillis',
        key: 'updatedAt',
        width: 180,
        render: when,
      },
      {
        title: t('scripts.updatedBy'),
        dataIndex: 'updatedBy',
        key: 'updatedBy',
        width: 160,
        render: (value: string, row: ScriptView) => (
          <IdentifierText id={value} label={row.updatedByName} />
        ),
      },
      {
        title: t('common.actions'),
        key: 'open',
        width: 110,
        render: (_: unknown, script: ScriptView) => (
          <Button
            size="small"
            onClick={() => {
              navigate(`${script.id}/content`);
              scrollToTop();
            }}
          >
            {t('scripts.open')}
          </Button>
        ),
      },
    ],
    [locale, navigate],
  );

  const kindRows = useMemo(() => {
    const counts = new Map<string, number>();
    for (const script of scripts?.records ?? []) {
      counts.set(script.kind, (counts.get(script.kind) ?? 0) + 1);
    }
    return [...counts.entries()].map(([name, value]) => ({ name, value }));
  }, [scripts]);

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
          report={props.report}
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

      <Card
        title={
          <Space size={8}>
            <CodeOutlined />
            {t('scripts.title')}
          </Space>
        }
        extra={
          <Space size={8} wrap>
            <ReadStamp lastReadAt={lastReadAt} stale={stale} />
            <Button
              size="small"
              icon={<ReloadOutlined />}
              loading={loading}
              onClick={() => void refresh()}
            >
              {t('common.refresh')}
            </Button>
            <Can button="scripts.create">
              <Button size="small" type="primary" onClick={openCreate}>
                {t('scripts.create')}
              </Button>
            </Can>
          </Space>
        }
      >
        <Flex vertical gap={12}>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
            {t('scripts.explainer')}
          </Typography.Paragraph>
          {notice !== null ? (
            <Alert
              type="success"
              showIcon
              closable
              title={notice}
              onClose={() => setNotice(null)}
            />
          ) : null}
          <InlineFailures failures={[readFailures.list]} onRetry={() => void refresh()} />
          <ReadableTable
            tableId="scripts-library"
            rowKey="id"
            size="small"
            pagination={false}
            tableLayout="fixed"
            scroll={{ x: 980 }}
            columns={columns}
            loading={loading && scripts === null}
            reading={scripts?.records ?? null}
            unreadText={t('scripts.unread')}
            emptyText={t('scripts.empty')}
            toolbarExtra={
              <PageBar
                page={scripts}
                marginTop={0}
                onChange={(current, size) => {
                  setPageNo(current);
                  setPageSize(size);
                }}
              />
            }
            expandable={{
              expandedRowRender: (script) => (
                <Space orientation="vertical" size={8} style={{ width: '100%' }}>
                  <Typography.Text type="secondary">
                    {t(script.kind === 'ARGV' ? 'scripts.argv' : 'scripts.body')}
                  </Typography.Text>
                  <pre style={BODY_STYLE}>{script.body}</pre>
                </Space>
              ),
            }}
          />
        </Flex>
      </Card>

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
