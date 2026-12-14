import {
  ArrowLeftOutlined,
  CopyOutlined,
  DeleteOutlined,
  DownloadOutlined,
  EditOutlined,
  EllipsisOutlined,
  PlayCircleOutlined,
  PlusOutlined,
  ReloadOutlined,
  RedoOutlined,
  UploadOutlined,
} from '@ant-design/icons';
import {
  Alert,
  App as AntApp,
  Button,
  Card,
  Collapse,
  Descriptions,
  Dropdown,
  Input,
  Modal,
  Pagination,
  Popconfirm,
  Result,
  Space,
  Switch,
  Tag,
  Typography,
} from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  copyPipeline,
  deletePipeline,
  exportPipelineDefinition,
  getPipeline,
  importPipelineDefinition,
  isFailure,
  listPipelines,
  listPipelineRuns,
  savePipelineAsTemplate,
  setPipelineEnabled,
  startPipeline,
  type Failure,
  type Page,
  type PipelineDefinitionSummaryView,
  type PipelineDefinitionView,
  type PipelineRunStatus,
  type PipelineRunSummaryView,
  type PipelineStageConfig,
  type PipelineTriggerSource,
} from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import { InlineFailures } from '../components/InlineFailures';
import { ReadableTable } from '../components/ReadableTable';
import { escalatedFailure } from '../components/failurePolicy';
import { t } from '../i18n/i18n';
import { useLiveRefresh } from '../hooks/useLiveRefresh';
import { useHashRoute } from '../hooks/useHashRoute';
import { Can, usePermissions } from '../permissions/PermissionProvider';
import { formatDurationSeconds, when } from '../utils/time';
import { failurePolicyKey, runIfKey, stageKindKey, triggerSourceKey } from './pipeline/i18n/labels';
import { PipelineAdmission } from './pipeline/PipelineAdmission';
import { PipelineChains } from './pipeline/PipelineChains';
import { PipelineGrants } from './pipeline/PipelineGrants';
import { PipelineEditor } from './pipeline/PipelineEditor';
import { PipelineRevisionPanel } from './pipeline/PipelineRevisionPanel';
import { PipelineRunDetail } from './pipeline/PipelineRunDetail';
import { PipelineStatusTag } from './pipeline/PipelineStatusTag';
import { PipelineTemplates } from './pipeline/PipelineTemplates';
import { PipelineTriggers } from './pipeline/PipelineTriggers';
import { ScreenHead } from '../components/ScreenHead';
import { useReadFailure } from '../hooks/useReadFailure';

const RETURN_CONTEXT_KEY = 'lp-pipelines-return-context';

type ReturnContext = {
  prefix: string;
  id: string;
  scrollTop: number;
};

function rememberReturnContext(prefix: string, id: string): void {
  try {
    sessionStorage.setItem(
      RETURN_CONTEXT_KEY,
      JSON.stringify({
        prefix,
        id,
        scrollTop:
          document.querySelector<HTMLElement>('.lp-page')?.scrollTop ??
          document.querySelector<HTMLElement>('.lp-content')?.scrollTop ??
          0,
      } satisfies ReturnContext),
    );
  } catch {
    // A private-mode tab cannot use sessionStorage; the route context is still preserved.
  }
}

function readReturnContext(): ReturnContext | null {
  try {
    const raw = sessionStorage.getItem(RETURN_CONTEXT_KEY);
    if (raw === null) return null;
    const parsed = JSON.parse(raw) as Partial<ReturnContext>;
    if (
      typeof parsed.prefix !== 'string' ||
      typeof parsed.id !== 'string' ||
      typeof parsed.scrollTop !== 'number'
    ) {
      sessionStorage.removeItem(RETURN_CONTEXT_KEY);
      return null;
    }
    return parsed as ReturnContext;
  } catch {
    return null;
  }
}

function clearReturnContext(): void {
  try {
    sessionStorage.removeItem(RETURN_CONTEXT_KEY);
  } catch {
    // Storage can be unavailable; focus restoration simply has no bookmark to consume.
  }
}

function positiveSegment(value: string | undefined, fallback: number): number {
  const parsed = Number(value);
  return Number.isInteger(parsed) && parsed > 0 ? parsed : fallback;
}

function encodeListName(name: string): string {
  return name.length === 0 ? '_' : encodeURIComponent(name);
}

function decodeListName(value: string | undefined): string {
  return value === undefined || value === '_' ? '' : decodeURIComponent(value);
}

export function PipelinesScreen(props: { report: Reporter }) {
  const { segments, navigate } = useHashRoute('pipelines');
  const permissions = usePermissions();
  // The list keeps its filter/page in the fragment (`#/pipelines/list/2/10/release`), so opening a
  // definition and coming back does not rebuild an unfiltered first page. A plain `#/pipelines/<id>`
  // remains valid; the extra `list` segment only carries context when the operator came from a filtered
  // or paged list.
  const listRoute = segments[1] === 'list';
  const listCurrent = listRoute ? positiveSegment(segments[2], 1) : 1;
  const listSize = listRoute ? positiveSegment(segments[3], DEFAULT_PAGE_SIZE) : DEFAULT_PAGE_SIZE;
  const listName = listRoute ? decodeListName(segments[4]) : '';
  const listPrefix = listRoute ? `list/${listCurrent}/${listSize}/${encodeListName(listName)}` : '';
  const listContext = `list/${listCurrent}/${listSize}/${encodeListName(listName)}`;
  const runRoute = !listRoute && segments[1] === 'runs';
  const templateRoute = !listRoute && segments[1] === 'templates';
  const admissionRoute = !listRoute && segments[1] === 'admission';
  const grantsRoute = !listRoute && segments[1] === 'grants';
  const definitionId = runRoute
    ? (segments[2] ?? null)
    : listRoute
      ? (segments[5] ?? null)
      : (segments[1] ?? null);
  const runId = runRoute ? (segments[3] ?? null) : listRoute ? (segments[6] ?? null) : null;
  if (!permissions.loaded) {
    return null;
  }
  const denied = <Result status="403" title={t('permission.denied')} />;
  const head = <ScreenHead code="shell.code.pipelines" title="nav.pipelines" />;
  if (grantsRoute) {
    return permissions.can('MANAGE_PIPELINE_GRANTS') ? (
      <>
        {head}
        <PipelineGrants report={props.report} onBack={() => navigate('')} />
      </>
    ) : (
      denied
    );
  }
  if (templateRoute) {
    return permissions.can('READ_PIPELINE_DETAILS') ? (
      <>
        {head}
        <PipelineTemplates
          report={props.report}
          onBack={() => navigate('')}
          onOpenDefinition={(id) => navigate(listPrefix.length > 0 ? `${listPrefix}/${id}` : id)}
        />
      </>
    ) : (
      denied
    );
  }
  if (admissionRoute) {
    const allowed =
      permissions.permissions?.platformAdmin === true || permissions.can('MANAGE_PIPELINE_QUOTA');
    return allowed ? (
      <>
        {head}
        <PipelineAdmission report={props.report} onBack={() => navigate('')} />
      </>
    ) : (
      denied
    );
  }
  if (definitionId && runId) {
    return permissions.can('READ_PIPELINE_DETAILS') ? (
      <>
        {head}
        <PipelineRunDetail
          runId={runId}
          definitionId={definitionId}
          report={props.report}
          onBack={() =>
            navigate(listPrefix.length > 0 ? `${listPrefix}/${definitionId}` : definitionId)
          }
        />
      </>
    ) : (
      denied
    );
  }
  if (definitionId) {
    return permissions.can('READ_PIPELINE_DETAILS') ? (
      <>
        {head}
        <PipelineDefinitionDetail
          id={definitionId}
          report={props.report}
          onBack={() => navigate(listRoute ? listPrefix : '')}
          onOpen={(id) => navigate(listRoute ? `${listPrefix}/${id}` : id)}
          onRun={(id) =>
            navigate(
              listPrefix.length > 0
                ? `${listPrefix}/${definitionId}/${id}`
                : `runs/${definitionId}/${id}`,
            )
          }
        />
      </>
    ) : (
      denied
    );
  }
  return (
    <>
      {head}
      <PipelineList
        report={props.report}
        current={listCurrent}
        size={listSize}
        name={listName}
        listPrefix={listPrefix}
        listContext={listContext}
        onPageChange={(next, nextSize) =>
          navigate(`list/${next}/${nextSize}/${encodeListName(listName)}`, true)
        }
        onNameChange={(next) => navigate(`list/1/${listSize}/${encodeListName(next)}`, true)}
        onOpen={(id) => navigate(`${listContext}/${id}`)}
        onOpenRun={(definitionId, runId) => navigate(`${listContext}/${definitionId}/${runId}`)}
        onOpenTemplates={() => navigate('templates')}
        onOpenGrants={() => navigate('grants')}
        onOpenAdmission={() => navigate('admission')}
      />
    </>
  );
}

function PipelineList(props: {
  report: Reporter;
  current: number;
  size: number;
  name: string;
  listPrefix: string;
  listContext: string;
  onPageChange: (current: number, size: number) => void;
  onNameChange: (name: string) => void;
  onOpen: (id: string) => void;
  onOpenRun: (definitionId: string, runId: string) => void;
  onOpenTemplates: () => void;
  onOpenGrants: () => void;
  onOpenAdmission: () => void;
}) {
  const permissions = usePermissions();
  const mayReadPipelines = permissions.can('READ_PIPELINES');
  const onReadFailure = props.report('pipeline-list');
  const onWriteFailure = props.report('pipeline-write');
  const [readFailure, setReadFailure] = useReadFailure();
  const [page, setPage] = useState<Page<PipelineDefinitionSummaryView> | null>(null);
  const { current, size, name } = props;
  // Opening a row unmounts this list; the fragment keeps page/filter, and this bookmark restores the
  // scroll position and puts focus back on the same row's Detail control. Consume it only once the row
  // exists: the first paint can still be a skeleton or a previous page while the answer is in flight.
  useEffect(() => {
    if (page === null) return;
    const target = readReturnContext();
    const prefix = props.listPrefix || props.listContext;
    // Browser Back/Forward restores focus itself. A forward navigation has usually already restored the
    // button and consumed the bookmark; do not steal focus again from the history-restored element.
    if (target === null || target.prefix !== prefix) return;
    let frame = 0;
    let cancelled = false;
    const restore = () => {
      if (cancelled) return;
      const button = document.querySelector<HTMLElement>(`[data-pipeline-return="${target.id}"]`);
      if (button) {
        const scroller =
          document.querySelector<HTMLElement>('.lp-page') ??
          document.querySelector<HTMLElement>('.lp-content');
        if (scroller) scroller.scrollTop = target.scrollTop;
        if (!button.matches(':focus')) button.focus({ preventScroll: true });
        clearReturnContext();
        return;
      }
      frame = requestAnimationFrame(restore);
    };
    frame = requestAnimationFrame(restore);
    return () => {
      cancelled = true;
      cancelAnimationFrame(frame);
    };
  }, [page, props.listPrefix, props.listContext]);
  const [loading, setLoading] = useState(true);
  const [editor, setEditor] = useState<PipelineDefinitionView | 'new' | null>(null);
  const [copying, setCopying] = useState<PipelineDefinitionSummaryView | null>(null);
  const [copyName, setCopyName] = useState('');
  const [busy, setBusy] = useState<string | null>(null);
  // The draft keeps typing off the URL and out of the fetch loop until the operator commits with Enter or
  // the search button; every keystroke used to refetch, so a long name meant a dozen requests.
  const [nameDraft, setNameDraft] = useState(name);
  useEffect(() => {
    setNameDraft(name);
  }, [name]);
  // Write actions close silently otherwise; a short confirmation is the difference between "did it work"
  // and a refreshed table nobody trusts.
  const { message } = AntApp.useApp();

  const reload = useCallback(async () => {
    setLoading(true);
    if (!mayReadPipelines) {
      setPage({ records: [], total: 0, current, size, pages: 0 });
      setReadFailure(null);
      onReadFailure(null);
      setLoading(false);
      return true;
    }
    const answer = await listPipelines(current, size, name || undefined);
    if (isFailure(answer)) {
      setReadFailure(answer);
      setPage(null);
    } else {
      setPage(answer);
      setReadFailure(null);
    }
    onReadFailure(escalatedFailure([isFailure(answer) ? answer : null]));
    setLoading(false);
    return !isFailure(answer);
  }, [current, size, name, mayReadPipelines, onReadFailure, setReadFailure]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reload, {
    subject: mayReadPipelines ? 'tenant-pipelines' : 'platform-admission',
  });
  // The live-refresh contract re-reads on mount and on a subject change; the page's own parameters are not
  // part of that. A filter or page change lands in the fragment first, so without this effect the table would
  // keep showing the previous slice until the next poll or focus event.
  useEffect(() => {
    void refresh();
  }, [refresh, current, size, name]);

  const run = useCallback(
    async (id: string) => {
      setBusy(id);
      const answer = await startPipeline(id);
      setBusy(null);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      props.onOpenRun(id, answer.id);
    },
    [onWriteFailure, props.onOpenRun],
  );

  const dryRun = useCallback(
    async (id: string) => {
      setBusy(id);
      const answer = await startPipeline(id, undefined, undefined, 5, true);
      setBusy(null);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      props.onOpenRun(id, answer.id);
    },
    [onWriteFailure, props.onOpenRun],
  );

  // biome-ignore lint/correctness/useExhaustiveDependencies: antd's message.success is a stable static API, not render state
  const remove = useCallback(
    async (row: PipelineDefinitionSummaryView) => {
      setBusy(row.id);
      const answer = await deletePipeline(row.id);
      setBusy(null);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      message.success(t('pipelines.deleteDone', { name: row.name }));
      void refresh();
    },
    [onWriteFailure, refresh, t],
  );

  const toggle = useCallback(
    async (row: PipelineDefinitionSummaryView) => {
      setBusy(row.id);
      const answer = await setPipelineEnabled(row.id, !row.enabled);
      setBusy(null);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      void refresh();
    },
    [onWriteFailure, refresh],
  );

  const copy = async () => {
    if (!copying) return;
    setBusy(copying.id);
    const answer = await copyPipeline(copying.id, copyName);
    setBusy(null);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    message.success(t('pipelines.copySaved', { name: copyName }));
    setCopying(null);
    setCopyName('');
    void refresh();
  };

  const columns = useMemo(
    () => [
      { title: t('common.name'), dataIndex: 'name', key: 'name' },
      {
        title: t('common.status'),
        key: 'status',
        render: (_: unknown, row: PipelineDefinitionSummaryView) =>
          row.lastRunStatus ? <PipelineStatusTag status={row.lastRunStatus} /> : <Tag>—</Tag>,
      },
      {
        title: t('pipelines.enabled'),
        dataIndex: 'enabled',
        key: 'enabled',
        render: (_: unknown, row: PipelineDefinitionSummaryView) => (
          <Can action="MANAGE_PIPELINES">
            <Switch
              checked={row.enabled}
              disabled={busy === row.id}
              aria-label={t(row.enabled ? 'pipelines.disableNamed' : 'pipelines.enableNamed', {
                name: row.name,
              })}
              onChange={() => void toggle(row)}
            />
          </Can>
        ),
      },
      {
        title: t('common.actions'),
        key: 'actions',
        render: (_: unknown, row: PipelineDefinitionSummaryView) => {
          // The two actions an operator reaches for sit in the row; the occasional ones (dry run, edit,
          // copy) sit behind one menu. Delete stays out of that menu on purpose - a destructive step should
          // not hide behind the same affordance as a routine one.
          const moreItems: { key: string; icon: ReactNode; label: string; disabled?: boolean }[] =
            [];
          if (permissions.can('RUN_PIPELINES')) {
            moreItems.push({
              key: 'dry-run',
              // The icon is decoration: without aria-hidden its own aria-label ("redo") would be read
              // out before the item's label.
              icon: <RedoOutlined aria-hidden="true" />,
              label: t('pipelines.dryRunAction'),
              disabled: !row.enabled || busy === row.id,
            });
          }
          if (permissions.can('MANAGE_PIPELINES')) {
            moreItems.push({
              key: 'edit',
              icon: <EditOutlined aria-hidden="true" />,
              label: t('pipelines.edit'),
            });
            moreItems.push({
              key: 'copy',
              icon: <CopyOutlined aria-hidden="true" />,
              label: t('pipelines.copy'),
            });
          }
          return (
            <Space wrap>
              <Can action="READ_PIPELINE_DETAILS">
                <Button
                  data-pipeline-return={row.id}
                  onClick={() => {
                    rememberReturnContext(props.listPrefix || props.listContext, row.id);
                    props.onOpen(row.id);
                  }}
                >
                  {t('common.detail')}
                </Button>
              </Can>
              <Can action="RUN_PIPELINES">
                <Button
                  type="primary"
                  icon={<PlayCircleOutlined />}
                  loading={busy === row.id}
                  disabled={!row.enabled}
                  onClick={() => void run(row.id)}
                >
                  {t('pipelines.run')}
                </Button>
              </Can>
              {moreItems.length > 0 ? (
                <Dropdown
                  trigger={['hover', 'click']}
                  menu={{
                    items: moreItems,
                    onClick: ({ key }) => {
                      if (key === 'dry-run') {
                        void dryRun(row.id);
                      } else if (key === 'edit') {
                        void getPipeline(row.id).then((answer) => {
                          if (!isFailure(answer)) setEditor(answer);
                        });
                      } else if (key === 'copy') {
                        setCopying(row);
                        setCopyName(`${row.name}-copy`);
                      }
                    },
                  }}
                >
                  <Button icon={<EllipsisOutlined />} aria-label={t('common.more')} />
                </Dropdown>
              ) : null}
              <Can action="MANAGE_PIPELINES">
                <Popconfirm
                  title={t('pipelines.deleteNamedConfirm', { name: row.name })}
                  onConfirm={() => void remove(row)}
                >
                  <Button
                    danger
                    icon={<DeleteOutlined />}
                    aria-label={t('pipelines.delete')}
                    loading={busy === row.id}
                  />
                </Popconfirm>
              </Can>
            </Space>
          );
        },
      },
    ],
    [
      t,
      permissions,
      busy,
      toggle,
      run,
      dryRun,
      remove,
      props.onOpen,
      props.listPrefix,
      props.listContext,
      setEditor,
      setCopying,
      setCopyName,
    ],
  );

  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <InlineFailures failures={[readFailure]} onRetry={() => void refresh()} />
        <div className="lp-toolbar">
          <Space wrap>
            {/* The page head already names the screen; this group keeps the primary action on the
                left so the toolbar reads as "do, then browse" rather than repeating the title. */}
            <Can action="MANAGE_PIPELINES">
              <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditor('new')}>
                {t('pipelines.create')}
              </Button>
            </Can>
          </Space>
          <Space wrap>
            <Can action="READ_PIPELINE_DETAILS">
              <Button onClick={props.onOpenTemplates}>{t('pipelines.templates.title')}</Button>
            </Can>
            <Can action="MANAGE_PIPELINE_GRANTS">
              <Button onClick={props.onOpenGrants}>{t('pipelines.grants.title')}</Button>
            </Can>
            {permissions.permissions?.platformAdmin === true ||
            permissions.can('MANAGE_PIPELINE_QUOTA') ? (
              <Button onClick={props.onOpenAdmission}>{t('pipelines.admission.title')}</Button>
            ) : null}
            <Input.Search
              allowClear
              placeholder={t('common.name')}
              value={nameDraft}
              onChange={(event) => setNameDraft(event.target.value)}
              onSearch={() => props.onNameChange(nameDraft)}
            />
            <Button
              icon={<ReloadOutlined />}
              aria-label={t('common.refresh')}
              loading={loading}
              onClick={() => void refresh()}
            />
          </Space>
        </div>
        <ReadableTable
          tableId="pipelines-definitions"
          rowKey="id"
          size="small"
          loading={loading}
          reading={page?.records ?? null}
          columns={columns}
          pagination={false}
          tableLabelKey="pipelines.title"
          unreadText={t('pipelines.list.unread')}
          emptyText={
            name.trim().length > 0 ? (
              <Space orientation="vertical" size={8}>
                <Typography.Text>{t('pipelines.list.filterEmpty', { name })}</Typography.Text>
                <Button size="small" onClick={() => props.onNameChange('')}>
                  {t('common.clearFilter')}
                </Button>
              </Space>
            ) : (
              <Typography.Text>{t('pipelines.empty')}</Typography.Text>
            )
          }
        />
        <Space>
          <Pagination
            current={current}
            pageSize={size}
            total={page?.total ?? 0}
            showSizeChanger
            onChange={(next, nextSize) => props.onPageChange(next, nextSize)}
          />
          <span>{lastReadAt?.toLocaleString() ?? ''}</span>
          {stale ? (
            <Tag color="warning">
              {t('common.readStale', { at: lastReadAt?.toLocaleString() ?? '' })}
            </Tag>
          ) : null}
        </Space>
      </Space>
      {editor ? (
        <PipelineEditor
          initial={editor === 'new' ? null : editor}
          // The edited definition's own switch, not the first row of the list: a list page can hold
          // definitions whose graph-editor flags differ, and the row the operator opened is the one that
          // counts. A brand-new definition has no row of its own, so the list's answer stays the proxy.
          graphEditorEnabled={
            editor === 'new'
              ? (page?.records[0]?.graphEditorEnabled ?? true)
              : editor.graphEditorEnabled
          }
          onCancel={() => setEditor(null)}
          onSaved={() => {
            setEditor(null);
            void refresh();
          }}
          report={props.report}
        />
      ) : null}
      <Modal
        title={t('pipelines.copy')}
        open={copying != null}
        onOk={() => void copy()}
        confirmLoading={busy != null}
        onCancel={() => setCopying(null)}
      >
        <Input value={copyName} onChange={(event) => setCopyName(event.target.value)} />
      </Modal>
    </Card>
  );
}

function PipelineDefinitionDetail(props: {
  id: string;
  report: Reporter;
  onBack: () => void;
  onOpen: (id: string) => void;
  onRun: (id: string) => void;
}) {
  const permissions = usePermissions();
  const onReadFailure = props.report('pipeline-detail');
  const onWriteFailure = props.report('pipeline-write');
  const [readFailures, setReadFailures] = useState<{
    definition?: Failure;
    history?: Failure;
  }>({});
  const [definition, setDefinition] = useState<PipelineDefinitionView | null>(null);
  const [history, setHistory] = useState<PipelineRunSummaryView[]>([]);
  const [loading, setLoading] = useState(true);
  const titleRef = useRef<HTMLHeadingElement>(null);
  const title = definition?.name ?? props.id;
  const definitionId = definition?.id ?? null;
  useEffect(() => {
    // A background refresh replaces the definition object; only the first arrival or a route change
    // should move focus to the title, not every poll.
    if (definitionId !== null) titleRef.current?.focus({ preventScroll: true });
  }, [definitionId]);
  const [editor, setEditor] = useState(false);
  const [savingTemplate, setSavingTemplate] = useState(false);
  const [templateName, setTemplateName] = useState('');
  const [busy, setBusy] = useState(false);

  const reload = useCallback(async () => {
    setLoading(true);
    const [definitionAnswer, historyAnswer] = await Promise.all([
      getPipeline(props.id),
      listPipelineRuns(props.id, undefined, 20),
    ]);
    const failures: { definition?: Failure; history?: Failure } = {};
    if (isFailure(definitionAnswer)) {
      failures.definition = definitionAnswer;
    } else {
      setDefinition(definitionAnswer);
    }
    if (isFailure(historyAnswer)) {
      failures.history = historyAnswer;
    } else {
      setHistory(historyAnswer.records);
    }
    setReadFailures(failures);
    onReadFailure(escalatedFailure(Object.values(failures)));
    setLoading(false);
    return Object.keys(failures).length === 0;
  }, [props.id, onReadFailure]);

  const { refresh } = useLiveRefresh(reload);

  const run = async () => {
    setBusy(true);
    const answer = await startPipeline(props.id);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    props.onRun(answer.id);
  };

  const dryRun = async () => {
    setBusy(true);
    const answer = await startPipeline(props.id, undefined, undefined, 5, true);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    props.onRun(answer.id);
  };

  const saveTemplate = async () => {
    setBusy(true);
    const answer = await savePipelineAsTemplate(props.id, templateName, definition?.description);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    setSavingTemplate(false);
    setTemplateName('');
  };

  const importFile = async (file: File | undefined) => {
    if (!file) return;
    setBusy(true);
    const answer = await importPipelineDefinition(file);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    props.onOpen(answer.id);
  };

  const exportDefinition = async (format: 'json' | 'yaml') => {
    setBusy(true);
    const answer = await exportPipelineDefinition(props.id, format);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    const url = URL.createObjectURL(answer.blob);
    const anchor = document.createElement('a');
    anchor.href = url;
    anchor.download = answer.filename;
    anchor.click();
    URL.revokeObjectURL(url);
  };

  if (!definition && !loading && readFailures.definition !== undefined) {
    return (
      <Card>
        <Space orientation="vertical" size={16} style={{ width: '100%' }}>
          <InlineFailures failures={[readFailures.definition]} onRetry={() => void refresh()} />
          <Button icon={<ArrowLeftOutlined aria-hidden="true" />} onClick={props.onBack}>
            {t('pipelines.title')}
          </Button>
        </Space>
      </Card>
    );
  }

  if (!definition && !loading) {
    return (
      <Alert
        type="error"
        action={<Button onClick={props.onBack}>{t('common.close')}</Button>}
        title={t('permission.denied')}
      />
    );
  }

  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <InlineFailures
          failures={[readFailures.definition, readFailures.history]}
          onRetry={() => void refresh()}
        />
        <Space wrap>
          <Button icon={<ArrowLeftOutlined aria-hidden="true" />} onClick={props.onBack}>
            {t('pipelines.title')}
          </Button>
          <h2 className="lp-detail-title" tabIndex={-1} ref={titleRef} aria-label={title}>
            {title}
          </h2>
          {/* The header keeps one primary action (run) and the routine edit. Export/import/template are
              occasional, so they live behind one named More menu instead of competing with run. */}
          <Dropdown
            menu={{
              items: [
                ...(permissions.can('MANAGE_PIPELINES')
                  ? [
                      {
                        key: 'import',
                        icon: <UploadOutlined aria-hidden="true" />,
                        label: t('pipelines.import'),
                      },
                    ]
                  : []),
                {
                  key: 'export-json',
                  icon: <DownloadOutlined aria-hidden="true" />,
                  label: t('pipelines.exportJson'),
                },
                {
                  key: 'export-yaml',
                  icon: <DownloadOutlined aria-hidden="true" />,
                  label: t('pipelines.exportYaml'),
                },
                ...(permissions.can('MANAGE_PIPELINES')
                  ? [
                      {
                        key: 'save-template',
                        label: t('pipelines.templates.save'),
                      },
                    ]
                  : []),
              ],
              onClick: ({ key }) => {
                if (key === 'import') {
                  document.getElementById(`pipeline-import-${props.id}`)?.click();
                } else if (key === 'export-json') {
                  void exportDefinition('json');
                } else if (key === 'export-yaml') {
                  void exportDefinition('yaml');
                } else if (key === 'save-template') {
                  setTemplateName(`${definition?.name ?? 'pipeline'}-template`);
                  setSavingTemplate(true);
                }
              },
            }}
          >
            <Button icon={<EllipsisOutlined />} aria-label={t('common.more')} />
          </Dropdown>
          <Can action="MANAGE_PIPELINES">
            <input
              id={`pipeline-import-${props.id}`}
              type="file"
              accept=".json,.yaml,.yml,application/json,application/yaml"
              hidden
              onChange={(event) => {
                void importFile(event.target.files?.[0]);
                event.target.value = '';
              }}
            />
            <Button icon={<EditOutlined />} onClick={() => setEditor(true)}>
              {t('pipelines.edit')}
            </Button>
          </Can>
          <Can action="RUN_PIPELINES">
            <Button
              type="primary"
              icon={<PlayCircleOutlined />}
              loading={busy}
              onClick={() => void run()}
            >
              {t('pipelines.run')}
            </Button>
            <Button loading={busy} onClick={() => void dryRun()}>
              {t('pipelines.dryRunAction')}
            </Button>
          </Can>
        </Space>
        {definition ? (
          <Descriptions
            column={2}
            items={[
              {
                key: 'version',
                label: t('common.version'),
                children: definition.definitionVersion,
              },
              {
                key: 'enabled',
                label: t('pipelines.enabled'),
                children: definition.enabled ? t('pipelines.enabled') : t('pipelines.disabled'),
              },
              {
                key: 'description',
                label: t('pipelines.description'),
                children: definition.description || '—',
              },
            ]}
          />
        ) : null}
        {definition ? (
          <>
            <PipelineTriggers definitionId={definition.id} report={props.report} />
            <PipelineRevisionPanel
              key={definition.definitionVersion}
              definitionId={definition.id}
              definitionVersion={definition.definitionVersion}
              report={props.report}
              onRestored={() => void refresh()}
            />
          </>
        ) : null}
        {definition ? <PipelineChains definitionId={definition.id} report={props.report} /> : null}
        {definition?.stages.map((stage) => (
          <Card
            key={stage.stageKey}
            size="small"
            title={`${stage.positionIndex + 1}. ${stage.stageKey} · ${t(stageKindKey(stage.kind))}`}
          >
            <Space wrap>
              <Tag>{t(failurePolicyKey(stage.failurePolicy))}</Tag>
              <Tag>{t(runIfKey(stage.runIf))}</Tag>
              <Tag>
                {t('pipelines.timeout')}: {formatDurationSeconds(stage.timeoutSeconds)}
              </Tag>
              {stage.parallelGroup ? <Tag color="blue">{stage.parallelGroup}</Tag> : null}
              {!stage.enabled ? <Tag>{t('pipelines.disabled')}</Tag> : null}
            </Space>
            <StageConfigSummary config={stage.config} />
            <Collapse
              size="small"
              items={[
                {
                  key: 'json',
                  label: t('pipelines.orchestration.jsonDetails'),
                  children: <pre>{JSON.stringify(stage.config, null, 2)}</pre>,
                },
              ]}
            />
          </Card>
        ))}
        <h3 className="lp-section-title">{t('pipelines.history')}</h3>
        <ReadableTable
          tableId="pipeline-history"
          rowKey="runNo"
          loading={loading}
          reading={history}
          emptyText={t('pipelines.history.empty')}
          columns={[
            { title: t('pipelines.runNo'), dataIndex: 'runNo' },
            {
              title: t('common.status'),
              dataIndex: 'status',
              render: (status: PipelineRunStatus) => <PipelineStatusTag status={status} />,
            },
            {
              title: t('pipelines.field.triggerSource'),
              dataIndex: 'triggerSource',
              render: (value: PipelineTriggerSource) => t(triggerSourceKey(value)),
            },
            {
              title: t('pipelines.field.startedAt'),
              dataIndex: 'startedAtEpochMillis',
              render: (value: number) => when(value),
            },
            {
              title: t('common.actions'),
              render: (_: unknown, row: PipelineRunSummaryView) => {
                const id = row.id;
                return id ? (
                  <Button onClick={() => props.onRun(id)}>{t('common.detail')}</Button>
                ) : null;
              },
            },
          ]}
          pagination={false}
        />
      </Space>
      <Modal
        title={t('pipelines.templates.save')}
        open={savingTemplate}
        onOk={() => void saveTemplate()}
        confirmLoading={busy}
        onCancel={() => setSavingTemplate(false)}
      >
        <Input
          value={templateName}
          onChange={(event) => setTemplateName(event.target.value)}
          placeholder={t('common.name')}
        />
      </Modal>
      {editor && definition ? (
        <PipelineEditor
          initial={definition}
          graphEditorEnabled={definition.graphEditorEnabled}
          onCancel={() => setEditor(false)}
          onSaved={() => {
            setEditor(false);
            void refresh();
          }}
          report={props.report}
        />
      ) : null}
    </Card>
  );
}

/** A stage's config as its readable field list, so the card answers "what does this stage do" without the
 *  operator opening raw JSON. The JSON stays one Collapse away for the audit case. */
function StageConfigSummary({ config }: { config: PipelineStageConfig }) {
  const entries = Object.entries(config as Record<string, unknown>).filter(
    ([, value]) =>
      value !== undefined &&
      value !== null &&
      value !== '' &&
      !(Array.isArray(value) && value.length === 0),
  );
  if (entries.length === 0) {
    return null;
  }
  return (
    <Space orientation="vertical" size={2} style={{ width: '100%' }}>
      {entries.map(([key, value]) => (
        <Typography.Text key={key} style={{ fontSize: 'var(--lp-font-xs)' }}>
          <Typography.Text code>{key}</Typography.Text>:{' '}
          {typeof value === 'object' ? JSON.stringify(value) : String(value)}
        </Typography.Text>
      ))}
    </Space>
  );
}
