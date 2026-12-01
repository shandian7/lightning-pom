import {
  CopyOutlined,
  DeleteOutlined,
  DownloadOutlined,
  EditOutlined,
  EllipsisOutlined,
  PlayCircleOutlined,
  PlusOutlined,
  ReloadOutlined,
  RedoOutlined,
  UndoOutlined,
  UploadOutlined,
} from '@ant-design/icons';
import {
  Alert,
  App as AntApp,
  Button,
  Card,
  Descriptions,
  Dropdown,
  Input,
  InputNumber,
  Modal,
  Pagination,
  Popconfirm,
  Result,
  Select,
  Space,
  Switch,
  Table,
  Tag,
  Typography,
} from 'antd';
import { useCallback, useEffect, useMemo, useState, type ReactNode } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  copyPipeline,
  createPipeline,
  deletePipeline,
  exportPipelineDefinition,
  getPipeline,
  getPipelineTemplate,
  importPipelineDefinition,
  isFailure,
  listAgents,
  listAlertChannels,
  listBuildConfigs,
  listPipelines,
  listPipelineRuns,
  listPipelineTemplates,
  listScripts,
  savePipelineAsTemplate,
  setPipelineEnabled,
  simulatePipeline,
  startPipeline,
  updatePipeline,
  type Agent,
  type AlertChannelView,
  type BuildConfigView,
  type Failure,
  type Page,
  type PipelineDefinitionSummaryView,
  type PipelineDefinitionView,
  type PipelineConcurrency,
  type PipelineFailurePolicy,
  type PipelineParameter,
  type PipelineRunIf,
  type PipelineRunStatus,
  type PipelineRunSummaryView,
  type PipelineSimulationView,
  type PipelineStageConfig,
  type PipelineStageKind,
  type PipelineStageWrite,
  type PipelineTemplateSummaryView,
  type PipelineTemplateView,
  type PipelineWrite,
  type ScriptView,
} from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import { InlineFailures } from '../components/InlineFailures';
import { ListSkeleton } from '../components/ListSkeleton';
import { escalatedFailure } from '../components/failurePolicy';
import { t, type MessageKey } from '../i18n/i18n';
import { useLiveRefresh } from '../hooks/useLiveRefresh';
import { useHashRoute } from '../hooks/useHashRoute';
import { Can, usePermissions } from '../permissions/PermissionProvider';
import { PipelineAdmission } from './pipeline/PipelineAdmission';
import { PipelineChains } from './pipeline/PipelineChains';
import { PipelineGrants } from './pipeline/PipelineGrants';
import { PipelineGraphEditor } from './pipeline/PipelineGraphEditor';
import { PipelineRevisionPanel } from './pipeline/PipelineRevisionPanel';
import { PipelineRunDetail } from './pipeline/PipelineRunDetail';
import { PipelineStatusTag } from './pipeline/PipelineStatusTag';
import { PipelineTemplates } from './pipeline/PipelineTemplates';
import { PipelineTriggers } from './pipeline/PipelineTriggers';
import {
  cloneStagesForInsertion,
  EDGE_WHEN_OPTIONS,
  isTerminalEdgeWhen,
} from './pipeline/graphModel';
import { useHistoryState } from './pipeline/useHistoryState';

const KIND_OPTIONS = [
  { value: 'BUILD', label: 'BUILD' },
  { value: 'SCRIPT', label: 'SCRIPT' },
  { value: 'RELEASE', label: 'RELEASE' },
  { value: 'NOTIFY', label: 'NOTIFY' },
  { value: 'APPROVAL', label: 'APPROVAL' },
];

export function PipelinesScreen(props: { report: Reporter }) {
  const { segments, navigate } = useHashRoute('pipelines');
  const permissions = usePermissions();
  const runRoute = segments[1] === 'runs';
  const templateRoute = segments[1] === 'templates';
  const admissionRoute = segments[1] === 'admission';
  const grantsRoute = segments[1] === 'grants';
  const definitionId = runRoute ? (segments[2] ?? null) : (segments[1] ?? null);
  const runId = runRoute ? (segments[3] ?? null) : null;
  if (!permissions.loaded) {
    return null;
  }
  const denied = <Result status="403" title={t('permission.denied')} />;
  if (grantsRoute) {
    return permissions.can('MANAGE_PIPELINE_GRANTS') ? (
      <PipelineGrants report={props.report} onBack={() => navigate('')} />
    ) : (
      denied
    );
  }
  if (templateRoute) {
    return permissions.can('READ_PIPELINE_DETAILS') ? (
      <PipelineTemplates
        report={props.report}
        onBack={() => navigate('')}
        onOpenDefinition={(id) => navigate(id)}
      />
    ) : (
      denied
    );
  }
  if (admissionRoute) {
    const allowed =
      permissions.permissions?.platformAdmin === true || permissions.can('MANAGE_PIPELINE_QUOTA');
    return allowed ? (
      <PipelineAdmission report={props.report} onBack={() => navigate('')} />
    ) : (
      denied
    );
  }
  if (definitionId && runId) {
    return permissions.can('READ_PIPELINE_DETAILS') ? (
      <PipelineRunDetail
        runId={runId}
        definitionId={definitionId}
        report={props.report}
        onBack={() => navigate(definitionId)}
      />
    ) : (
      denied
    );
  }
  if (definitionId) {
    return permissions.can('READ_PIPELINE_DETAILS') ? (
      <PipelineDefinitionDetail
        id={definitionId}
        report={props.report}
        onBack={() => navigate('')}
        onOpen={(id) => navigate(id)}
        onRun={(id) => navigate(`runs/${definitionId}/${id}`)}
      />
    ) : (
      denied
    );
  }
  return (
    <PipelineList
      report={props.report}
      onOpen={(id) => navigate(id)}
      onOpenTemplates={() => navigate('templates')}
      onOpenGrants={() => navigate('grants')}
      onOpenAdmission={() => navigate('admission')}
    />
  );
}

function PipelineList(props: {
  report: Reporter;
  onOpen: (id: string) => void;
  onOpenTemplates: () => void;
  onOpenGrants: () => void;
  onOpenAdmission: () => void;
}) {
  const permissions = usePermissions();
  const mayReadPipelines = permissions.can('READ_PIPELINES');
  const onReadFailure = props.report('pipeline-list');
  const onWriteFailure = props.report('pipeline-write');
  const [readFailure, setReadFailure] = useState<Failure | null>(null);
  const [page, setPage] = useState<Page<PipelineDefinitionSummaryView> | null>(null);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(DEFAULT_PAGE_SIZE);
  const [name, setName] = useState('');
  const [loading, setLoading] = useState(true);
  const [editor, setEditor] = useState<PipelineDefinitionView | 'new' | null>(null);
  const [copying, setCopying] = useState<PipelineDefinitionSummaryView | null>(null);
  const [copyName, setCopyName] = useState('');
  const [busy, setBusy] = useState<string | null>(null);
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
  }, [current, size, name, mayReadPipelines, onReadFailure]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reload, {
    subject: mayReadPipelines ? 'tenant-pipelines' : 'platform-admission',
  });

  const run = async (id: string) => {
    setBusy(id);
    const answer = await startPipeline(id);
    setBusy(null);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    props.onOpen(`runs/${id}/${answer.id}`);
  };

  const dryRun = async (id: string) => {
    setBusy(id);
    const answer = await startPipeline(id, undefined, undefined, 5, true);
    setBusy(null);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    props.onOpen(`runs/${id}/${answer.id}`);
  };

  const remove = async (row: PipelineDefinitionSummaryView) => {
    setBusy(row.id);
    const answer = await deletePipeline(row.id);
    setBusy(null);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    message.success(t('pipelines.deleteDone', { name: row.name }));
    void refresh();
  };

  const toggle = async (row: PipelineDefinitionSummaryView) => {
    setBusy(row.id);
    const answer = await setPipelineEnabled(row.id, !row.enabled);
    setBusy(null);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    void refresh();
  };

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

  const columns = [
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
        const moreItems: { key: string; icon: ReactNode; label: string; disabled?: boolean }[] = [];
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
              <Button onClick={() => props.onOpen(row.id)}>{t('common.detail')}</Button>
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
              <Popconfirm title={`${t('pipelines.delete')}?`} onConfirm={() => void remove(row)}>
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
  ];

  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <InlineFailures failures={[readFailure]} onRetry={() => void refresh()} />
        <div className="lp-toolbar">
          <Space wrap>
            <Typography.Title level={3}>{t('pipelines.title')}</Typography.Title>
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
              value={name}
              onChange={(event) => setName(event.target.value)}
              onSearch={() => void refresh()}
            />
            <Button
              icon={<ReloadOutlined />}
              aria-label={t('common.refresh')}
              loading={loading}
              onClick={() => void refresh()}
            />
          </Space>
        </div>
        {/* The first read in flight is a skeleton, not a spinner over an empty table that reads as "no
            pipelines yet" before the answer has landed. When the answer lands empty, the table's own
            empty slot carries the sentence - one illustration, not two stacked. */}
        {loading && page === null ? (
          <ListSkeleton />
        ) : (
          <Table
            rowKey="id"
            loading={loading}
            dataSource={page?.records ?? []}
            columns={columns}
            pagination={false}
            locale={{ emptyText: t('pipelines.empty') }}
            caption={
              <span className="lp-visually-hidden">{t('pipelines.title')}</span>
            }
          />
        )}
        <Space>
          <Pagination
            current={current}
            pageSize={size}
            total={page?.total ?? 0}
            showSizeChanger
            onChange={(next, nextSize) => {
              setCurrent(next);
              setSize(nextSize);
            }}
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
  const onReadFailure = props.report('pipeline-detail');
  const onWriteFailure = props.report('pipeline-write');
  const [readFailures, setReadFailures] = useState<{
    definition?: Failure;
    history?: Failure;
  }>({});
  const [definition, setDefinition] = useState<PipelineDefinitionView | null>(null);
  const [history, setHistory] = useState<PipelineRunSummaryView[]>([]);
  const [loading, setLoading] = useState(true);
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
          <Button onClick={props.onBack}>← {t('pipelines.title')}</Button>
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
          <Button onClick={props.onBack}>← {t('pipelines.title')}</Button>
          <Typography.Title level={3}>{definition?.name ?? props.id}</Typography.Title>
          <Button
            icon={<DownloadOutlined />}
            loading={busy}
            onClick={() => void exportDefinition('json')}
          >
            {t('pipelines.exportJson')}
          </Button>
          <Button
            icon={<DownloadOutlined />}
            loading={busy}
            onClick={() => void exportDefinition('yaml')}
          >
            {t('pipelines.exportYaml')}
          </Button>
          <Can action="MANAGE_PIPELINES">
            <Button
              icon={<UploadOutlined />}
              loading={busy}
              onClick={() => document.getElementById(`pipeline-import-${props.id}`)?.click()}
            >
              {t('pipelines.import')}
            </Button>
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
          <Can action="MANAGE_PIPELINES">
            <Button
              onClick={() => {
                setTemplateName(`${definition?.name ?? 'pipeline'}-template`);
                setSavingTemplate(true);
              }}
            >
              {t('pipelines.templates.save')}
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
                children: definition.enabled ? 'ON' : 'OFF',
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
            title={`${stage.positionIndex + 1}. ${stage.stageKey} · ${stage.kind}`}
          >
            <Space wrap>
              <Tag>{stage.failurePolicy}</Tag>
              <Tag>{stage.runIf}</Tag>
              <Tag>{stage.timeoutSeconds}s</Tag>
              {stage.parallelGroup ? <Tag color="blue">{stage.parallelGroup}</Tag> : null}
              {!stage.enabled ? <Tag>DISABLED</Tag> : null}
            </Space>
            <pre>{JSON.stringify(stage.config, null, 2)}</pre>
          </Card>
        ))}
        <Typography.Title level={4}>{t('pipelines.history')}</Typography.Title>
        <Table
          rowKey="runNo"
          loading={loading}
          dataSource={history}
          columns={[
            { title: t('pipelines.runNo'), dataIndex: 'runNo' },
            {
              title: t('common.status'),
              dataIndex: 'status',
              render: (status: PipelineRunStatus) => <PipelineStatusTag status={status} />,
            },
            { title: 'triggerSource', dataIndex: 'triggerSource' },
            { title: 'startedAtEpochMillis', dataIndex: 'startedAtEpochMillis' },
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

type References = {
  builds: BuildConfigView[];
  scripts: ScriptView[];
  agents: Agent[];
  channels: AlertChannelView[];
};

function PipelineEditor(props: {
  initial: PipelineDefinitionView | null;
  graphEditorEnabled: boolean;
  onCancel: () => void;
  onSaved: () => void;
  report: Reporter;
}) {
  const onWriteFailure = props.report('pipeline-write');
  const initialDraft = {
    name: props.initial?.name ?? '',
    description: props.initial?.description ?? '',
    enabled: props.initial?.enabled ?? true,
    formatVersion: props.initial?.formatVersion ?? 1,
    maxParallelStages: props.initial?.maxParallelStages ?? 8,
    maxParallelInstances: props.initial?.maxParallelInstances ?? 100,
    defaultFailurePolicy: props.initial?.defaultFailurePolicy
      ? props.initial.defaultFailurePolicy
      : ('STOP_PIPELINE' as PipelineFailurePolicy),
    runTimeoutSeconds: props.initial?.runTimeoutSeconds ?? 86400,
    concurrency: props.initial?.concurrency ?? null,
    stages: props.initial?.stages.map((stage) => ({ ...stage, config: { ...stage.config } })) ?? [
      newStage(),
    ],
  };
  const history = useHistoryState(initialDraft);
  const draft = history.value;
  const { name, description, enabled, stages } = draft;
  const formatVersion = draft.formatVersion;
  const [selectedStageKey, setSelectedStageKey] = useState<string | null>(null);
  const [templates, setTemplates] = useState<PipelineTemplateSummaryView[]>([]);
  const [selectedTemplateId, setSelectedTemplateId] = useState<string | null>(null);
  const [simulation, setSimulation] = useState<PipelineSimulationView | null>(null);
  const [simulating, setSimulating] = useState(false);
  const [references, setReferences] = useState<References>({
    builds: [],
    scripts: [],
    agents: [],
    channels: [],
  });
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [parametersText, setParametersText] = useState(() =>
    JSON.stringify(props.initial?.parameters ?? [], null, 2),
  );
  const [concurrencyEnabled, setConcurrencyEnabled] = useState(Boolean(props.initial?.concurrency));

  useEffect(() => {
    let alive = true;
    void Promise.all([
      listBuildConfigs(1, 200),
      listScripts(1, 200),
      listAgents(1, 200),
      listAlertChannels(1, 200),
    ]).then(([builds, scripts, agents, channels]) => {
      if (!alive || ![builds, scripts, agents, channels].every((answer) => !isFailure(answer))) {
        return;
      }
      setReferences({
        builds: (builds as Page<BuildConfigView>).records,
        scripts: (scripts as Page<ScriptView>).records,
        agents: (agents as Page<Agent>).records,
        channels: (channels as Page<AlertChannelView>).records,
      });
    });
    return () => {
      alive = false;
    };
  }, []);

  useEffect(() => {
    if (!props.graphEditorEnabled) {
      return;
    }
    let alive = true;
    void listPipelineTemplates(1, 200).then((answer) => {
      if (alive && !isFailure(answer) && answer && Array.isArray(answer.records)) {
        setTemplates(answer.records.filter((template) => !template.shared));
      }
    });
    return () => {
      alive = false;
    };
  }, [props.graphEditorEnabled]);

  const updateStage = (index: number, patch: Partial<PipelineStageWrite>) => {
    const previous = stages[index];
    const renamed = patch.stageKey && previous && patch.stageKey !== previous.stageKey;
    history.update((current) => ({
      ...current,
      stages: current.stages.map((row, i) => {
        if (i === index) return { ...row, ...patch };
        if (
          renamed &&
          (row.dependsOn ?? []).some((dependency) => dependency.stageKey === previous?.stageKey)
        ) {
          return {
            ...row,
            dependsOn: (row.dependsOn ?? []).map((dependency) =>
              dependency.stageKey === previous?.stageKey
                ? { ...dependency, stageKey: patch.stageKey ?? dependency.stageKey }
                : dependency,
            ),
          };
        }
        return row;
      }),
    }));
    if (renamed && selectedStageKey === previous?.stageKey) {
      setSelectedStageKey(patch.stageKey ?? null);
    }
  };

  const updateConfig = (index: number, patch: Partial<PipelineStageConfig>) => {
    history.update((current) => ({
      ...current,
      stages: current.stages.map((row, i) =>
        i === index ? { ...row, config: { ...row.config, ...patch } } : row,
      ),
    }));
  };

  const setStages = useCallback(
    (next: PipelineStageWrite[] | ((rows: PipelineStageWrite[]) => PipelineStageWrite[])) => {
      history.update((current) => ({
        ...current,
        stages: typeof next === 'function' ? next(current.stages) : next,
      }));
    },
    [history.update],
  );

  const patchDraft = (patch: Partial<typeof draft>) => {
    history.update((current) => ({ ...current, ...patch }));
  };

  const patchConcurrency = (patch: Partial<PipelineConcurrency>) => {
    patchDraft({
      concurrency: {
        key: draft.concurrency?.key ?? '',
        maxActiveRuns: draft.concurrency?.maxActiveRuns ?? 1,
        maxActiveStages: draft.concurrency?.maxActiveStages ?? null,
        onLimit: draft.concurrency?.onLimit ?? 'QUEUE',
        queueTtlSeconds: draft.concurrency?.queueTtlSeconds ?? 3600,
        priority: draft.concurrency?.priority ?? 5,
        ...patch,
      },
    });
  };

  const templateOptions = useMemo(
    () => templates.map((template) => ({ id: template.id, name: template.name })),
    [templates],
  );
  const loadTemplateStages = useCallback(
    async (templateId: string) => {
      const answer = await getPipelineTemplate(templateId);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return [];
      }
      return (answer as PipelineTemplateView).stages;
    },
    [onWriteFailure],
  );

  const insertTemplate = async () => {
    if (!selectedTemplateId) return;
    const answer = await getPipelineTemplate(selectedTemplateId);
    if (isFailure(answer)) return onWriteFailure(answer);
    const template = answer as PipelineTemplateView;
    const reserved = new Set(stages.map((stage) => stage.stageKey));
    const inserted = cloneStagesForInsertion(template.stages, reserved);
    setStages((rows) => [
      ...rows,
      ...inserted.map((stage, index) => ({ ...stage, positionIndex: rows.length + index })),
    ]);
    setSelectedTemplateId(null);
  };

  const dryRun = async () => {
    if (!props.initial) return;
    // The simulator answers for the saved definition, but the parameter values the draft declares are
    // input to that run, and they used to be dropped: every trial ran with an empty parameter set.
    let parameters: Record<string, unknown> | undefined;
    if (formatVersion === 2 && parametersText.trim().length > 0) {
      try {
        const parsed = JSON.parse(parametersText);
        if (!Array.isArray(parsed)) throw new Error('not an array');
        const defaults = (parsed as PipelineParameter[])
          .filter((parameter) => parameter.default !== undefined)
          .map((parameter) => [parameter.name, parameter.default] as const);
        parameters = defaults.length === 0 ? undefined : Object.fromEntries(defaults);
      } catch {
        setError(t('pipelines.options.parametersInvalid'));
        return;
      }
    }
    setSimulating(true);
    const answer = await simulatePipeline(
      props.initial.id,
      parameters === undefined ? { dryRun: true } : { dryRun: true, parameters },
    );
    setSimulating(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    setSimulation(answer);
  };

  const save = async () => {
    setError(null);
    try {
      let parameters: PipelineParameter[] | undefined;
      if (formatVersion === 2) {
        try {
          const parsed = JSON.parse(parametersText);
          if (!Array.isArray(parsed)) throw new Error('not an array');
          parameters = parsed as PipelineParameter[];
        } catch {
          setError(t('pipelines.options.parametersInvalid'));
          return;
        }
      }
      const body: PipelineWrite = {
        name,
        description,
        enabled,
        formatVersion,
        ...(formatVersion === 2
          ? {
              maxParallelStages: draft.maxParallelStages,
              maxParallelInstances: draft.maxParallelInstances,
              defaultFailurePolicy: draft.defaultFailurePolicy,
              runTimeoutSeconds: draft.runTimeoutSeconds,
              parameters,
              concurrency: concurrencyEnabled
                ? (draft.concurrency ?? {
                    key: '',
                    maxActiveRuns: 1,
                    maxActiveStages: null,
                    onLimit: 'QUEUE',
                    queueTtlSeconds: 3600,
                    priority: 5,
                  })
                : null,
            }
          : {}),
        stages: stages.map((stage, index) => ({
          ...stage,
          positionIndex: index,
          configVersion: stage.configVersion ?? 1,
          config: normalizeConfig(stage),
          timeoutSeconds:
            stage.kind === 'APPROVAL'
              ? (stage.config.approvalTimeoutSeconds ?? 3600)
              : stage.timeoutSeconds,
        })),
      };
      setSaving(true);
      const answer = props.initial
        ? await updatePipeline(props.initial.id, body)
        : await createPipeline(body);
      setSaving(false);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      props.onSaved();
    } catch (cause) {
      setSaving(false);
      setError(cause instanceof Error ? cause.message : String(cause));
    }
  };

  const visibleStages = stages
    .map((stage, index) => ({ stage, index }))
    .filter(({ stage }) => !selectedStageKey || stage.stageKey === selectedStageKey);

  return (
    <Modal
      title={props.initial ? t('pipelines.edit') : t('pipelines.create')}
      open
      width={1440}
      onCancel={props.onCancel}
      onOk={() => void save()}
      confirmLoading={saving}
    >
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        {error ? <Alert type="error" title={error} /> : null}
        <Space wrap>
          <Button icon={<UndoOutlined />} disabled={!history.canUndo} onClick={history.undo}>
            {t('common.undo')}
          </Button>
          <Button icon={<RedoOutlined />} disabled={!history.canRedo} onClick={history.redo}>
            {t('common.redo')}
          </Button>
          <Select
            aria-label={t('pipelines.templates.title')}
            placeholder={t('pipelines.templates.title')}
            value={selectedTemplateId}
            onChange={setSelectedTemplateId}
            options={templates.map((template) => ({ value: template.id, label: template.name }))}
            style={{ minWidth: 240 }}
          />
          <Button disabled={!selectedTemplateId} onClick={() => void insertTemplate()}>
            {t('pipelines.templates.instantiate')}
          </Button>
          <Space>
            {t('pipelines.orchestration.v2')}
            <Switch
              checked={formatVersion === 2}
              onChange={(value) => patchDraft({ formatVersion: value ? 2 : 1 })}
            />
          </Space>
          <Button disabled={!props.initial} loading={simulating} onClick={() => void dryRun()}>
            {t('pipelines.orchestration.dryRun')}
          </Button>
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
            {t('pipelines.orchestration.dryRunSavedOnly')}
          </Typography.Text>
        </Space>
        {simulation ? (
          <Card
            size="small"
            title={
              <>
                <Tag color="blue">{t('pipelines.orchestration.dryRunBadge')}</Tag>
                {t('pipelines.orchestration.simulation')}
              </>
            }
            extra={
              <Button size="small" onClick={() => setSimulation(null)}>
                {t('common.close')}
              </Button>
            }
          >
            <Space orientation="vertical" size={8} style={{ width: '100%' }}>
              <Space wrap>
                <Tag>
                  {t('pipelines.orchestration.matrixInstances')}: {simulation.matrixInstances}
                </Tag>
                <Tag>
                  {t('pipelines.orchestration.loopInstances')}: {simulation.loopInstances}
                </Tag>
                <Tag>
                  {t('pipelines.orchestration.concurrencyPeak')}:{' '}
                  {simulation.expectedConcurrencyPeak}
                </Tag>
              </Space>
              <Descriptions
                column={1}
                size="small"
                items={[
                  {
                    key: 'order',
                    label: t('pipelines.orchestration.topologicalOrder'),
                    children: simulation.topologicalOrder.join(' → ') || '—',
                  },
                  {
                    key: 'critical',
                    label: t('pipelines.graph.criticalPath'),
                    children: simulation.criticalPath.join(' → ') || '—',
                  },
                  {
                    key: 'conditions',
                    label: t('pipelines.orchestration.conditionResults'),
                    children:
                      Object.entries(simulation.conditionResults)
                        .map(([key, value]) => `${key}=${value}`)
                        .join(', ') || '—',
                  },
                  {
                    key: 'joins',
                    label: t('pipelines.orchestration.joinResults'),
                    children:
                      Object.entries(simulation.joinResults)
                        .map(([key, value]) => `${key}=${value}`)
                        .join(', ') || '—',
                  },
                ]}
              />
              {simulation.warnings.length ? (
                <Alert type="warning" showIcon title={simulation.warnings.join('; ')} />
              ) : null}
              {simulation.errors.length ? (
                <Alert type="error" showIcon title={simulation.errors.join('; ')} />
              ) : null}
            </Space>
          </Card>
        ) : null}
        {formatVersion === 2 ? (
          <Card size="small" title={t('pipelines.options.title')}>
            <Space orientation="vertical" size={12} style={{ width: '100%' }}>
              <Space wrap size={24}>
                <label htmlFor="pipeline-max-stages">
                  {t('pipelines.options.maxParallelStages')}
                  <InputNumber
                    id="pipeline-max-stages"
                    min={1}
                    max={64}
                    value={draft.maxParallelStages}
                    onChange={(value) => patchDraft({ maxParallelStages: value ?? 1 })}
                  />
                </label>
                <label htmlFor="pipeline-max-instances">
                  {t('pipelines.options.maxParallelInstances')}
                  <InputNumber
                    id="pipeline-max-instances"
                    min={1}
                    max={1000}
                    value={draft.maxParallelInstances}
                    onChange={(value) => patchDraft({ maxParallelInstances: value ?? 1 })}
                  />
                </label>
                <label htmlFor="pipeline-failure-policy">
                  {t('pipelines.options.defaultFailurePolicy')}
                  <Select
                    id="pipeline-failure-policy"
                    value={draft.defaultFailurePolicy}
                    onChange={(value) => patchDraft({ defaultFailurePolicy: value })}
                    options={[
                      { value: 'STOP_PIPELINE', label: 'STOP_PIPELINE' },
                      { value: 'STOP_BRANCH', label: 'STOP_BRANCH' },
                      { value: 'CONTINUE', label: 'CONTINUE' },
                    ]}
                    style={{ minWidth: 180 }}
                  />
                </label>
                <label htmlFor="pipeline-run-timeout">
                  {t('pipelines.options.runTimeoutSeconds')}
                  <InputNumber
                    id="pipeline-run-timeout"
                    min={1}
                    max={86400}
                    value={draft.runTimeoutSeconds}
                    onChange={(value) => patchDraft({ runTimeoutSeconds: value ?? 86400 })}
                  />
                </label>
              </Space>
              <Space wrap size={24} align="center">
                <Space>
                  <Switch checked={concurrencyEnabled} onChange={setConcurrencyEnabled} />
                  {t('pipelines.options.concurrency')}
                </Space>
                {concurrencyEnabled ? (
                  <>
                    <label htmlFor="pipeline-concurrency-key">
                      {t('pipelines.options.concurrencyKey')}
                      <Input
                        id="pipeline-concurrency-key"
                        value={draft.concurrency?.key ?? ''}
                        placeholder="definition:<definitionId>"
                        onChange={(event) => patchConcurrency({ key: event.target.value })}
                      />
                    </label>
                    <label htmlFor="pipeline-concurrency-runs">
                      {t('pipelines.options.maxActiveRuns')}
                      <InputNumber
                        id="pipeline-concurrency-runs"
                        min={1}
                        max={100}
                        value={draft.concurrency?.maxActiveRuns ?? 1}
                        onChange={(value) => patchConcurrency({ maxActiveRuns: value ?? 1 })}
                      />
                    </label>
                    <label htmlFor="pipeline-concurrency-limit">
                      {t('pipelines.options.onLimit')}
                      <Select
                        id="pipeline-concurrency-limit"
                        value={draft.concurrency?.onLimit ?? 'QUEUE'}
                        onChange={(value) => patchConcurrency({ onLimit: value })}
                        options={[
                          { value: 'QUEUE', label: 'QUEUE' },
                          { value: 'SKIP', label: 'SKIP' },
                          { value: 'FAIL', label: 'FAIL' },
                        ]}
                        style={{ minWidth: 140 }}
                      />
                    </label>
                    <label htmlFor="pipeline-concurrency-ttl">
                      {t('pipelines.options.queueTtlSeconds')}
                      <InputNumber
                        id="pipeline-concurrency-ttl"
                        min={60}
                        max={86400}
                        value={draft.concurrency?.queueTtlSeconds ?? 3600}
                        onChange={(value) => patchConcurrency({ queueTtlSeconds: value ?? 3600 })}
                      />
                    </label>
                    <label htmlFor="pipeline-concurrency-priority">
                      {t('pipelines.options.priority')}
                      <InputNumber
                        id="pipeline-concurrency-priority"
                        min={0}
                        max={9}
                        value={draft.concurrency?.priority ?? 5}
                        onChange={(value) => patchConcurrency({ priority: value ?? 5 })}
                      />
                    </label>
                  </>
                ) : null}
              </Space>
              <label htmlFor="pipeline-parameters">
                {t('pipelines.options.parameters')}
                <Input.TextArea
                  id="pipeline-parameters"
                  value={parametersText}
                  onChange={(event) => setParametersText(event.target.value)}
                  autoSize={{ minRows: 4, maxRows: 12 }}
                  spellCheck={false}
                />
              </label>
            </Space>
          </Card>
        ) : null}
        <Space.Compact block>
          <Space.Addon>{t('common.name')}</Space.Addon>
          <Input
            aria-label={t('common.name')}
            value={name}
            onChange={(event) => patchDraft({ name: event.target.value })}
          />
        </Space.Compact>
        <Typography.Text>{t('pipelines.description')}</Typography.Text>
        <Input.TextArea
          aria-label={t('pipelines.description')}
          value={description}
          onChange={(event) => patchDraft({ description: event.target.value })}
        />
        <Space>
          {t('pipelines.enabled')}
          <Switch checked={enabled} onChange={(value) => patchDraft({ enabled: value })} />
        </Space>
        {props.graphEditorEnabled ? (
          <PipelineGraphEditor
            stages={stages}
            onChange={setStages}
            onInspect={setSelectedStageKey}
            templates={templateOptions}
            onLoadTemplateStages={loadTemplateStages}
            onUndo={history.undo}
            onRedo={history.redo}
            canUndo={history.canUndo}
            canRedo={history.canRedo}
          />
        ) : null}
        {selectedStageKey ? (
          <Button onClick={() => setSelectedStageKey(null)}>{t('pipelines.stages')}</Button>
        ) : null}
        {visibleStages.map(({ stage, index }) => (
          <Card
            key={`${stage.stageKey}-${stage.kind}`}
            size="small"
            title={`${index + 1}. ${stage.stageKey || 'stage'}`}
            extra={
              <Button
                danger
                onClick={() => setStages((rows) => rows.filter((_, i) => i !== index))}
              >
                {t('common.delete')}
              </Button>
            }
          >
            <Space orientation="vertical" size={12} style={{ width: '100%' }}>
              <Space wrap>
                <Space.Compact>
                  <Space.Addon>{t('pipelines.stageKey')}</Space.Addon>
                  <Input
                    aria-label={t('pipelines.stageKey')}
                    value={stage.stageKey}
                    onChange={(event) => updateStage(index, { stageKey: event.target.value })}
                  />
                </Space.Compact>
                <Select
                  aria-label={t('pipelines.kind')}
                  value={stage.kind}
                  options={KIND_OPTIONS}
                  onChange={(kind) =>
                    updateStage(index, {
                      kind: kind as PipelineStageKind,
                      config: configForKind(kind as PipelineStageKind, references),
                      timeoutSeconds: defaultTimeout(kind as PipelineStageKind),
                    })
                  }
                />
                <Select
                  aria-label={t('pipelines.failurePolicy')}
                  value={stage.failurePolicy ?? 'STOP'}
                  options={[
                    { value: 'STOP', label: 'STOP' },
                    { value: 'CONTINUE', label: 'CONTINUE' },
                  ]}
                  onChange={(failurePolicy) =>
                    updateStage(index, { failurePolicy: failurePolicy as PipelineFailurePolicy })
                  }
                />
                <Select
                  aria-label={t('pipelines.runIf')}
                  value={index === 0 ? 'ON_SUCCESS' : (stage.runIf ?? 'ON_SUCCESS')}
                  options={[
                    { value: 'ON_SUCCESS', label: 'ON_SUCCESS' },
                    { value: 'ON_FAILURE', label: 'ON_FAILURE' },
                    { value: 'ALWAYS', label: 'ALWAYS' },
                  ]}
                  disabled={index === 0}
                  onChange={(runIf) => updateStage(index, { runIf: runIf as PipelineRunIf })}
                />
                <Space.Compact>
                  <Space.Addon>{t('pipelines.timeout')}</Space.Addon>
                  <Input
                    aria-label={t('pipelines.timeout')}
                    type="number"
                    value={stage.timeoutSeconds}
                    onChange={(event) =>
                      updateStage(index, { timeoutSeconds: Number(event.target.value) })
                    }
                  />
                </Space.Compact>
                <Space.Compact>
                  <Space.Addon>{t('pipelines.parallelGroup')}</Space.Addon>
                  <Input
                    aria-label={t('pipelines.parallelGroup')}
                    value={stage.parallelGroup ?? ''}
                    placeholder={t('pipelines.parallelGroup')}
                    onChange={(event) =>
                      updateStage(index, {
                        parallelGroup: event.target.value.trim() || null,
                      })
                    }
                  />
                </Space.Compact>
                <Switch onChange={(value) => updateStage(index, { enabled: value })} />
              </Space>
              <StageConfigEditor
                stage={stage}
                index={index}
                stages={stages}
                references={references}
                updateConfig={updateConfig}
                updateStage={updateStage}
              />
              {formatVersion === 2 ? (
                <StageOrchestrationEditor
                  stage={stage}
                  index={index}
                  stages={stages}
                  updateStage={updateStage}
                />
              ) : null}
            </Space>
          </Card>
        ))}
        <Button icon={<PlusOutlined />} onClick={() => setStages((rows) => [...rows, newStage()])}>
          {t('pipelines.addStage')}
        </Button>
      </Space>
    </Modal>
  );
}

function StageConfigEditor(props: {
  stage: PipelineStageWrite;
  index: number;
  stages: PipelineStageWrite[];
  references: References;
  updateConfig: (index: number, patch: Partial<PipelineStageConfig>) => void;
  updateStage: (index: number, patch: Partial<PipelineStageWrite>) => void;
}) {
  const { stage, index, references, updateConfig, updateStage } = props;
  const upstreams = props.stages.slice(0, index).filter((candidate) => candidate.kind === 'BUILD');
  if (stage.kind === 'BUILD') {
    return (
      <Select
        aria-label={t('pipelines.buildConfig')}
        style={{ width: '100%' }}
        placeholder={t('pipelines.buildConfig')}
        value={stage.config.buildConfigId}
        options={references.builds.map((build) => ({ value: build.id, label: build.name }))}
        onChange={(buildConfigId) => updateConfig(index, { buildConfigId })}
      />
    );
  }
  if (stage.kind === 'SCRIPT') {
    return (
      <Space orientation="vertical" style={{ width: '100%' }}>
        <Select
          aria-label={t('pipelines.script')}
          style={{ width: '100%' }}
          placeholder={t('pipelines.script')}
          value={stage.config.scriptId}
          options={references.scripts.map((script) => ({ value: script.id, label: script.name }))}
          onChange={(scriptId) => updateConfig(index, { scriptId })}
        />
        <Select
          mode="multiple"
          aria-label={t('pipelines.agent')}
          style={{ width: '100%' }}
          placeholder={t('pipelines.agent')}
          value={stage.config.agentId ? [stage.config.agentId] : (stage.config.agentIds ?? [])}
          options={references.agents.map((agent) => ({ value: agent.id, label: agent.name }))}
          onChange={(agentIds: string[]) =>
            updateConfig(index, {
              agentId: agentIds.length === 1 ? agentIds[0] : null,
              agentIds: agentIds.length > 1 ? agentIds : [],
            })
          }
        />
        <JsonMapInput
          label={t('pipelines.variables')}
          value={stage.config.variables}
          onChange={(variables) => updateConfig(index, { variables })}
        />
        <JsonMapInput
          label={t('pipelines.secretRefs')}
          value={stage.config.secretRefs}
          onChange={(secretRefs) => updateConfig(index, { secretRefs })}
        />
        <JsonMapInput
          label={t('pipelines.environment')}
          value={stage.config.environment}
          onChange={(environment) => updateConfig(index, { environment })}
        />
      </Space>
    );
  }
  if (stage.kind === 'RELEASE') {
    const targets = stage.config.targets ?? [];
    return (
      <Space orientation="vertical" style={{ width: '100%' }}>
        <Select
          aria-label={t('pipelines.configVersion')}
          style={{ width: '100%' }}
          value={stage.configVersion ?? 1}
          options={[
            { value: 1, label: 'v1' },
            { value: 2, label: 'v2' },
          ]}
          onChange={(configVersion) => updateStage(index, { configVersion })}
        />
        <Select
          mode="multiple"
          aria-label={t('pipelines.upstream')}
          style={{ width: '100%' }}
          placeholder={t('pipelines.upstream')}
          value={
            stage.config.upstreamStageKeys?.length
              ? stage.config.upstreamStageKeys
              : stage.config.upstreamStageKey
                ? [stage.config.upstreamStageKey]
                : []
          }
          options={upstreams.map((upstream) => ({
            value: upstream.stageKey,
            label: upstream.stageKey,
          }))}
          onChange={(upstreamStageKeys: string[]) =>
            updateConfig(index, {
              upstreamStageKey: upstreamStageKeys.length === 1 ? upstreamStageKeys[0] : null,
              upstreamStageKeys: upstreamStageKeys.length > 1 ? upstreamStageKeys : [],
            })
          }
        />
        {targets.map((target, targetIndex) => (
          <Space
            key={`${target.agentId}-${target.rootId}-${target.path}-${target.replaceExisting}`}
            wrap
          >
            {(stage.configVersion ?? 1) === 2 ? (
              <Select
                aria-label={t('pipelines.targetUpstream')}
                placeholder={t('pipelines.targetUpstream')}
                value={target.upstreamStageKey}
                options={(stage.config.upstreamStageKeys?.length
                  ? stage.config.upstreamStageKeys
                  : stage.config.upstreamStageKey
                    ? [stage.config.upstreamStageKey]
                    : []
                ).map((key) => ({ value: key, label: key }))}
                onChange={(upstreamStageKey) =>
                  updateConfig(index, {
                    targets: targets.map((row, i) =>
                      i === targetIndex ? { ...row, upstreamStageKey } : row,
                    ),
                  })
                }
              />
            ) : null}
            <Select
              aria-label={t('pipelines.agent')}
              placeholder={t('pipelines.agent')}
              value={target.agentId}
              options={references.agents.map((agent) => ({ value: agent.id, label: agent.name }))}
              onChange={(agentId) =>
                updateConfig(index, {
                  targets: targets.map((row, i) => (i === targetIndex ? { ...row, agentId } : row)),
                })
              }
            />
            <Input
              aria-label={t('pipelines.root')}
              placeholder={t('pipelines.root')}
              value={target.rootId}
              onChange={(event) =>
                updateConfig(index, {
                  targets: targets.map((row, i) =>
                    i === targetIndex ? { ...row, rootId: event.target.value } : row,
                  ),
                })
              }
            />
            <Input
              aria-label={t('pipelines.path')}
              placeholder={t('pipelines.path')}
              value={target.path}
              onChange={(event) =>
                updateConfig(index, {
                  targets: targets.map((row, i) =>
                    i === targetIndex ? { ...row, path: event.target.value } : row,
                  ),
                })
              }
            />
            <Switch
              checked={target.replaceExisting}
              onChange={(replaceExisting) =>
                updateConfig(index, {
                  targets: targets.map((row, i) =>
                    i === targetIndex ? { ...row, replaceExisting } : row,
                  ),
                })
              }
            />
            <Button
              danger
              onClick={() =>
                updateConfig(index, { targets: targets.filter((_, i) => i !== targetIndex) })
              }
            >
              ×
            </Button>
          </Space>
        ))}
        <Button
          onClick={() =>
            updateConfig(index, {
              targets: [
                ...targets,
                {
                  agentId: references.agents[0]?.id ?? '',
                  rootId: '',
                  path: '',
                  replaceExisting: false,
                },
              ],
            })
          }
        >
          + {t('pipelines.targets')}
        </Button>
      </Space>
    );
  }
  if (stage.kind === 'APPROVAL') {
    return (
      <Space orientation="vertical" style={{ width: '100%' }}>
        <Input.TextArea
          aria-label={t('pipelines.approverIds')}
          placeholder={t('pipelines.approverIds')}
          value={(stage.config.approverIds ?? []).join('\n')}
          onChange={(event) =>
            updateConfig(index, {
              approverIds: event.target.value
                .split(/[\n,]+/)
                .map((value) => value.trim())
                .filter(Boolean),
            })
          }
        />
        <Space.Compact>
          <Space.Addon>{t('pipelines.timeout')}</Space.Addon>
          <Input
            aria-label={t('pipelines.approvalTimeout')}
            type="number"
            min={1}
            max={86400}
            value={stage.config.approvalTimeoutSeconds ?? 3600}
            onChange={(event) =>
              updateConfig(index, { approvalTimeoutSeconds: Number(event.target.value) })
            }
          />
        </Space.Compact>
        <Typography.Text>{t('pipelines.approvalTimeoutAction')}</Typography.Text>
      </Space>
    );
  }
  return (
    <Space orientation="vertical" style={{ width: '100%' }}>
      <Select
        aria-label={t('pipelines.channel')}
        style={{ width: '100%' }}
        placeholder={t('pipelines.channel')}
        value={stage.config.channelId}
        options={references.channels.map((channel) => ({ value: channel.id, label: channel.name }))}
        onChange={(channelId) => updateConfig(index, { channelId })}
      />
      <Select
        aria-label={t('pipelines.template')}
        style={{ width: '100%' }}
        placeholder={t('pipelines.template')}
        value={stage.config.templateId}
        options={[
          { value: 'PIPELINE_RUN_RESULT', label: 'PIPELINE_RUN_RESULT' },
          { value: 'PIPELINE_RUN_FAILED', label: 'PIPELINE_RUN_FAILED' },
        ]}
        onChange={(templateId) => updateConfig(index, { templateId })}
      />
      <JsonMapInput
        label={t('pipelines.variables')}
        value={stage.config.variables}
        onChange={(variables) => updateConfig(index, { variables })}
      />
    </Space>
  );
}

function JsonMapInput(props: {
  label: string;
  value?: Record<string, string>;
  onChange: (value: Record<string, string>) => void;
}) {
  const incoming = useMemo(() => JSON.stringify(props.value ?? {}), [props.value]);
  const [text, setText] = useState(() => JSON.stringify(props.value ?? {}, null, 2));
  const [source, setSource] = useState(incoming);
  if (incoming !== source) {
    setSource(incoming);
    setText(JSON.stringify(props.value ?? {}, null, 2));
  }
  return (
    <>
      <Typography.Text>{props.label}</Typography.Text>
      <Input.TextArea
        aria-label={props.label}
        value={text}
        onChange={(event) => {
          const raw = event.target.value;
          setText(raw);
          try {
            const value = JSON.parse(raw) as unknown;
            if (value && typeof value === 'object' && !Array.isArray(value)) {
              const record = value as Record<string, string>;
              setSource(JSON.stringify(record));
              props.onChange(record);
            }
          } catch {
            // The save path reports malformed JSON below.
          }
        }}
      />
    </>
  );
}

function JsonInput(props: { label: string; value: unknown; onChange: (value: unknown) => void }) {
  const incoming = useMemo(() => JSON.stringify(props.value ?? null), [props.value]);
  const [text, setText] = useState(() => JSON.stringify(props.value ?? null, null, 2));
  const [source, setSource] = useState(incoming);
  const [invalid, setInvalid] = useState(false);
  if (incoming !== source) {
    setSource(incoming);
    setText(JSON.stringify(props.value ?? null, null, 2));
    setInvalid(false);
  }
  return (
    <>
      <Typography.Text>{props.label}</Typography.Text>
      <Input.TextArea
        aria-label={props.label}
        value={text}
        status={invalid ? 'error' : undefined}
        onChange={(event) => {
          const raw = event.target.value;
          setText(raw);
          try {
            const value = JSON.parse(raw) as unknown;
            setSource(JSON.stringify(value));
            props.onChange(value);
            setInvalid(false);
          } catch {
            setInvalid(true);
          }
        }}
      />
      {invalid ? (
        <Typography.Text type="danger">{t('pipelines.orchestration.invalidJson')}</Typography.Text>
      ) : null}
    </>
  );
}

const JOIN_MODES = ['ALL', 'ANY', 'QUORUM'] as const;
const RETRY_BACKOFF = ['FIXED', 'EXPONENTIAL'] as const;
const RETRY_ON = ['FAILED', 'TIMEOUT', 'ABNORMAL'] as const;
const MATRIX_FAILURE_MODES = ['ALL', 'QUORUM', 'ANY'] as const;
const MATRIX_COLLECT = ['LIST', 'MAP', 'FIRST'] as const;
const REPEAT_MODES = ['FOR_EACH', 'WHILE'] as const;
const SUB_MODES = ['SYNC', 'ASYNC'] as const;
const OUTPUT_TYPES = ['STRING', 'NUMBER', 'BOOLEAN', 'JSON', 'SECRET'] as const;

function StageOrchestrationEditor(props: {
  stage: PipelineStageWrite;
  index: number;
  stages: PipelineStageWrite[];
  updateStage: (index: number, patch: Partial<PipelineStageWrite>) => void;
}) {
  const { stage, index, stages, updateStage } = props;
  const upstreams = stages.slice(0, index);
  const patch = (value: Partial<PipelineStageWrite>) => updateStage(index, value);
  const dependsOn = stage.dependsOn ?? [];
  const retry = stage.retry;
  const matrix = stage.matrix;
  const repeat = stage.repeat;
  const subPipeline = stage.pipeline;
  const outputs = stage.outputs ?? [];
  return (
    <Space orientation="vertical" size={8} style={{ width: '100%' }}>
      <Typography.Text strong>{t('pipelines.orchestration.title')}</Typography.Text>

      <Typography.Text type="secondary">{t('pipelines.orchestration.dependsOn')}</Typography.Text>
      {dependsOn.map((dependency, dependencyIndex) => (
        // biome-ignore lint/suspicious/noArrayIndexKey: rows are fully controlled while editing and a row's identity is its position until it is removed.
        <Space key={`${dependency.stageKey}-${dependencyIndex}`} wrap>
          <Select
            aria-label={t('pipelines.orchestration.upstream')}
            style={{ minWidth: 200 }}
            value={dependency.stageKey}
            options={upstreams.map((row) => ({ value: row.stageKey, label: row.stageKey }))}
            onChange={(value) =>
              patch({
                dependsOn: dependsOn.map((row, i) =>
                  i === dependencyIndex ? { ...row, stageKey: value } : row,
                ),
              })
            }
          />
          <Select
            aria-label={t('pipelines.orchestration.when')}
            style={{ minWidth: 140 }}
            value={isTerminalEdgeWhen(dependency.when) ? (dependency.when ?? null) : null}
            placeholder={t('pipelines.orchestration.expression')}
            options={EDGE_WHEN_OPTIONS.map((option) => ({
              value: option,
              label: t(`pipelines.graph.when.${option}` as MessageKey),
            }))}
            onChange={(value) =>
              patch({
                dependsOn: dependsOn.map((row, i) =>
                  i === dependencyIndex ? { ...row, when: value } : row,
                ),
              })
            }
          />
          {!isTerminalEdgeWhen(dependency.when) ? (
            <Input
              style={{ width: 260 }}
              value={dependency.when ?? ''}
              placeholder="${build.outputs.ok}"
              onChange={(event) =>
                patch({
                  dependsOn: dependsOn.map((row, i) =>
                    i === dependencyIndex ? { ...row, when: event.target.value } : row,
                  ),
                })
              }
            />
          ) : null}
          <Button
            danger
            size="small"
            icon={<DeleteOutlined />}
            onClick={() => patch({ dependsOn: dependsOn.filter((_, i) => i !== dependencyIndex) })}
          />
        </Space>
      ))}
      <Button
        size="small"
        disabled={upstreams.length === 0}
        icon={<PlusOutlined />}
        onClick={() =>
          patch({
            dependsOn: [
              ...dependsOn,
              { stageKey: upstreams[upstreams.length - 1]?.stageKey ?? '', when: 'SUCCESS' },
            ],
          })
        }
      >
        {t('pipelines.orchestration.addDependency')}
      </Button>

      <Space wrap>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.join')}</Space.Addon>
          <Select
            aria-label={t('pipelines.orchestration.join')}
            style={{ minWidth: 110 }}
            value={stage.join?.mode ?? 'ALL'}
            options={JOIN_MODES.map((mode) => ({ value: mode, label: mode }))}
            onChange={(mode) =>
              patch({
                join: {
                  mode: mode as 'ALL' | 'ANY' | 'QUORUM',
                  quorum: mode === 'QUORUM' ? (stage.join?.quorum ?? 2) : null,
                  cancelRemaining: stage.join?.cancelRemaining ?? false,
                },
              })
            }
          />
        </Space.Compact>
        {(stage.join?.mode ?? 'ALL') === 'QUORUM' ? (
          <Space.Compact>
            <Space.Addon>{t('pipelines.orchestration.quorum')}</Space.Addon>
            <Input
              aria-label={t('pipelines.orchestration.quorum')}
              type="number"
              style={{ width: 80 }}
              value={stage.join?.quorum ?? 2}
              onChange={(event) =>
                patch({
                  join: {
                    mode: 'QUORUM',
                    quorum: Number(event.target.value),
                    cancelRemaining: stage.join?.cancelRemaining ?? false,
                  },
                })
              }
            />
          </Space.Compact>
        ) : null}
        <Space>
          {t('pipelines.orchestration.cancelRemaining')}
          <Switch
            checked={stage.join?.cancelRemaining ?? false}
            onChange={(value) =>
              patch({
                join: {
                  mode: stage.join?.mode ?? 'ALL',
                  quorum: stage.join?.quorum ?? null,
                  cancelRemaining: value,
                },
              })
            }
          />
        </Space>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.concurrencyKey')}</Space.Addon>
          <Input
            aria-label={t('pipelines.orchestration.concurrencyKey')}
            style={{ width: 200 }}
            value={stage.concurrencyKey ?? ''}
            onChange={(event) => patch({ concurrencyKey: event.target.value.trim() || null })}
          />
        </Space.Compact>
      </Space>

      <Space wrap>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.stageCondition')}</Space.Addon>
          <Input
            aria-label={t('pipelines.orchestration.stageCondition')}
            style={{ width: 260 }}
            value={stage.when ?? ''}
            placeholder="${params.canary}"
            onChange={(event) => patch({ when: event.target.value.trim() || null })}
          />
        </Space.Compact>
      </Space>

      <Space wrap>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.retry')}</Space.Addon>
          <Switch
            checked={retry != null}
            onChange={(value) =>
              patch({
                retry: value
                  ? {
                      maxAttempts: 2,
                      backoff: 'FIXED',
                      initialDelaySeconds: 5,
                      maxDelaySeconds: 60,
                      retryOn: ['FAILED'],
                    }
                  : null,
              })
            }
          />
        </Space.Compact>
        {retry ? (
          <>
            <Space.Compact>
              <Space.Addon>maxAttempts</Space.Addon>
              <Input
                aria-label="maxAttempts"
                type="number"
                style={{ width: 70 }}
                value={retry.maxAttempts}
                onChange={(event) =>
                  patch({
                    retry: { ...retry, maxAttempts: Number(event.target.value) },
                  })
                }
              />
            </Space.Compact>
            <Select
              aria-label="backoff"
              style={{ minWidth: 130 }}
              value={retry.backoff}
              options={RETRY_BACKOFF.map((mode) => ({ value: mode, label: mode }))}
              onChange={(backoff) =>
                patch({ retry: { ...retry, backoff: backoff as 'FIXED' | 'EXPONENTIAL' } })
              }
            />
            <Space.Compact>
              <Space.Addon>initialDelay</Space.Addon>
              <Input
                aria-label="initialDelaySeconds"
                type="number"
                style={{ width: 70 }}
                value={retry.initialDelaySeconds}
                onChange={(event) =>
                  patch({
                    retry: { ...retry, initialDelaySeconds: Number(event.target.value) },
                  })
                }
              />
            </Space.Compact>
            <Space.Compact>
              <Space.Addon>maxDelay</Space.Addon>
              <Input
                aria-label="maxDelaySeconds"
                type="number"
                style={{ width: 70 }}
                value={retry.maxDelaySeconds}
                onChange={(event) =>
                  patch({
                    retry: { ...retry, maxDelaySeconds: Number(event.target.value) },
                  })
                }
              />
            </Space.Compact>
            <Select
              aria-label="retryOn"
              mode="multiple"
              style={{ minWidth: 180 }}
              value={retry.retryOn}
              options={RETRY_ON.map((mode) => ({ value: mode, label: mode }))}
              onChange={(retryOn) =>
                patch({
                  retry: {
                    ...retry,
                    retryOn: retryOn as Array<'FAILED' | 'TIMEOUT' | 'ABNORMAL'>,
                  },
                })
              }
            />
          </>
        ) : null}
      </Space>

      <Space wrap>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.matrix')}</Space.Addon>
          <Switch
            checked={matrix != null}
            onChange={(value) =>
              patch({
                matrix: value
                  ? { axes: {}, maxInstances: 8, failureMode: 'ALL', collect: 'LIST' }
                  : null,
              })
            }
          />
        </Space.Compact>
        {matrix ? (
          <>
            <Space.Compact>
              <Space.Addon>maxInstances</Space.Addon>
              <Input
                aria-label="matrixMaxInstances"
                type="number"
                style={{ width: 70 }}
                value={matrix.maxInstances}
                onChange={(event) =>
                  patch({
                    matrix: { ...matrix, maxInstances: Number(event.target.value) },
                  })
                }
              />
            </Space.Compact>
            <Select
              aria-label="matrixFailureMode"
              style={{ minWidth: 110 }}
              value={matrix.failureMode}
              options={MATRIX_FAILURE_MODES.map((mode) => ({ value: mode, label: mode }))}
              onChange={(failureMode) =>
                patch({
                  matrix: {
                    ...matrix,
                    failureMode: failureMode as 'ALL' | 'QUORUM' | 'ANY',
                  },
                })
              }
            />
            <Select
              aria-label="matrixCollect"
              style={{ minWidth: 100 }}
              value={matrix.collect}
              options={MATRIX_COLLECT.map((mode) => ({ value: mode, label: mode }))}
              onChange={(collect) =>
                patch({
                  matrix: { ...matrix, collect: collect as 'LIST' | 'MAP' | 'FIRST' },
                })
              }
            />
          </>
        ) : null}
      </Space>
      {matrix ? (
        <Space wrap>
          <JsonInput
            label={t('pipelines.orchestration.matrixAxes')}
            value={matrix.axes}
            onChange={(value) =>
              patch({
                matrix: {
                  ...matrix,
                  axes: (value ?? {}) as Record<string, unknown>,
                },
              })
            }
          />
          <JsonInput
            label={t('pipelines.orchestration.matrixInclude')}
            value={matrix.include ?? null}
            onChange={(value) =>
              patch({
                matrix: {
                  ...matrix,
                  include: Array.isArray(value)
                    ? (value as Array<Record<string, unknown>>)
                    : undefined,
                },
              })
            }
          />
          <JsonInput
            label={t('pipelines.orchestration.matrixExclude')}
            value={matrix.exclude ?? null}
            onChange={(value) =>
              patch({
                matrix: {
                  ...matrix,
                  exclude: Array.isArray(value)
                    ? (value as Array<Record<string, unknown>>)
                    : undefined,
                },
              })
            }
          />
        </Space>
      ) : null}

      <Space wrap>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.repeat')}</Space.Addon>
          <Switch
            checked={repeat != null}
            onChange={(value) =>
              patch({
                repeat: value
                  ? { mode: 'FOR_EACH', maxIterations: 100, maxParallel: 1, failureMode: 'ALL' }
                  : null,
              })
            }
          />
        </Space.Compact>
        {repeat ? (
          <>
            <Select
              aria-label="repeatMode"
              style={{ minWidth: 120 }}
              value={repeat.mode}
              options={REPEAT_MODES.map((mode) => ({ value: mode, label: mode }))}
              onChange={(mode) =>
                patch({ repeat: { ...repeat, mode: mode as 'FOR_EACH' | 'WHILE' } })
              }
            />
            <Input
              aria-label="repeatItems"
              style={{ width: 220 }}
              placeholder={t('pipelines.orchestration.repeatItems')}
              value={repeat.items ?? ''}
              onChange={(event) =>
                patch({ repeat: { ...repeat, items: event.target.value || null } })
              }
            />
            <Input
              aria-label="repeatWhen"
              style={{ width: 220 }}
              placeholder="${item.ready}"
              value={repeat.when ?? ''}
              onChange={(event) =>
                patch({ repeat: { ...repeat, when: event.target.value || null } })
              }
            />
            <Space.Compact>
              <Space.Addon>maxIter</Space.Addon>
              <Input
                aria-label="maxIterations"
                type="number"
                style={{ width: 70 }}
                value={repeat.maxIterations}
                onChange={(event) =>
                  patch({
                    repeat: { ...repeat, maxIterations: Number(event.target.value) },
                  })
                }
              />
            </Space.Compact>
            <Space.Compact>
              <Space.Addon>maxPar</Space.Addon>
              <Input
                aria-label="repeatMaxParallel"
                type="number"
                style={{ width: 70 }}
                value={repeat.maxParallel}
                onChange={(event) =>
                  patch({
                    repeat: { ...repeat, maxParallel: Number(event.target.value) },
                  })
                }
              />
            </Space.Compact>
            <Select
              aria-label="repeatFailureMode"
              style={{ minWidth: 110 }}
              value={repeat.failureMode}
              options={MATRIX_FAILURE_MODES.map((mode) => ({ value: mode, label: mode }))}
              onChange={(failureMode) =>
                patch({
                  repeat: {
                    ...repeat,
                    failureMode: failureMode as 'ALL' | 'QUORUM' | 'ANY',
                  },
                })
              }
            />
          </>
        ) : null}
      </Space>

      <Space wrap>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.subPipeline')}</Space.Addon>
          <Switch
            checked={subPipeline != null}
            onChange={(value) =>
              patch({ pipeline: value ? { definitionId: '', mode: 'SYNC' } : null })
            }
          />
        </Space.Compact>
        {subPipeline ? (
          <>
            <Input
              aria-label="subPipelineDefinitionId"
              style={{ width: 280 }}
              placeholder={t('pipelines.orchestration.subPipelineId')}
              value={subPipeline.definitionId}
              onChange={(event) =>
                patch({
                  pipeline: { ...subPipeline, definitionId: event.target.value.trim() },
                })
              }
            />
            <Select
              aria-label="subPipelineMode"
              style={{ minWidth: 100 }}
              value={subPipeline.mode}
              options={SUB_MODES.map((mode) => ({ value: mode, label: mode }))}
              onChange={(mode) =>
                patch({ pipeline: { ...subPipeline, mode: mode as 'SYNC' | 'ASYNC' } })
              }
            />
            <Input
              aria-label="subPipelineVersion"
              type="number"
              style={{ width: 90 }}
              placeholder="version"
              value={subPipeline.version ?? ''}
              onChange={(event) =>
                patch({
                  pipeline: {
                    ...subPipeline,
                    version: event.target.value ? Number(event.target.value) : null,
                  },
                })
              }
            />
          </>
        ) : null}
      </Space>
      {subPipeline ? (
        <Space wrap>
          <JsonInput
            label={t('pipelines.orchestration.subParameters')}
            value={subPipeline.parameters ?? {}}
            onChange={(value) =>
              patch({
                pipeline: {
                  ...subPipeline,
                  parameters: (value ?? {}) as Record<string, string>,
                },
              })
            }
          />
          <JsonInput
            label={t('pipelines.orchestration.subOutputMapping')}
            value={subPipeline.outputMapping ?? {}}
            onChange={(value) =>
              patch({
                pipeline: {
                  ...subPipeline,
                  outputMapping: (value ?? {}) as Record<string, string>,
                },
              })
            }
          />
          <JsonInput
            label={t('pipelines.orchestration.subArtifactMapping')}
            value={subPipeline.artifactMapping ?? {}}
            onChange={(value) =>
              patch({
                pipeline: {
                  ...subPipeline,
                  artifactMapping: (value ?? {}) as Record<string, string>,
                },
              })
            }
          />
        </Space>
      ) : null}

      <div>
        <Typography.Text strong>{t('pipelines.orchestration.outputs')}</Typography.Text>
        {outputs.map((output, outputIndex) => (
          // biome-ignore lint/suspicious/noArrayIndexKey: output rows are unnamed while being typed, so position is the only stable identity.
          <Space key={`${output.name}-${outputIndex}`} wrap style={{ marginTop: 4 }}>
            <Input
              aria-label="outputName"
              style={{ width: 160 }}
              placeholder="name"
              value={output.name}
              onChange={(event) =>
                patch({
                  outputs: outputs.map((row, i) =>
                    i === outputIndex ? { ...row, name: event.target.value } : row,
                  ),
                })
              }
            />
            <Select
              aria-label="outputType"
              style={{ width: 110 }}
              value={output.type}
              options={OUTPUT_TYPES.map((type) => ({ value: type, label: type }))}
              onChange={(type) =>
                patch({
                  outputs: outputs.map((row, i) =>
                    i === outputIndex
                      ? { ...row, type: type as (typeof OUTPUT_TYPES)[number] }
                      : row,
                  ),
                })
              }
            />
            <Input
              aria-label="outputFrom"
              style={{ width: 220 }}
              placeholder="${upstream.outputs.result}"
              value={output.from}
              onChange={(event) =>
                patch({
                  outputs: outputs.map((row, i) =>
                    i === outputIndex ? { ...row, from: event.target.value } : row,
                  ),
                })
              }
            />
            <Space>
              secret
              <Switch
                checked={output.secret}
                onChange={(value) =>
                  patch({
                    outputs: outputs.map((row, i) =>
                      i === outputIndex ? { ...row, secret: value } : row,
                    ),
                  })
                }
              />
            </Space>
            <Button
              danger
              size="small"
              icon={<DeleteOutlined />}
              onClick={() => patch({ outputs: outputs.filter((_, i) => i !== outputIndex) })}
            />
          </Space>
        ))}
        <Button
          size="small"
          icon={<PlusOutlined />}
          style={{ marginTop: 4 }}
          onClick={() =>
            patch({
              outputs: [
                ...outputs,
                { name: '', type: 'STRING', from: '', secret: false, collect: 'LIST' },
              ],
            })
          }
        >
          {t('pipelines.orchestration.addOutput')}
        </Button>
      </div>
    </Space>
  );
}

function newStage(): PipelineStageWrite {
  return {
    stageKey: `stage-${crypto.randomUUID().slice(0, 8)}`,
    kind: 'BUILD',
    positionIndex: 0,
    configVersion: 1,
    config: { buildConfigId: undefined },
    failurePolicy: 'STOP',
    runIf: 'ON_SUCCESS',
    timeoutSeconds: 2100,
    enabled: true,
  };
}

function configForKind(kind: PipelineStageKind, references: References): PipelineStageConfig {
  if (kind === 'BUILD') return { buildConfigId: references.builds[0]?.id };
  if (kind === 'SCRIPT')
    return {
      scriptId: references.scripts[0]?.id,
      agentId: references.agents[0]?.id,
      variables: {},
      secretRefs: {},
      environment: {},
    };
  if (kind === 'RELEASE') return { upstreamStageKey: undefined, targets: [] };
  if (kind === 'PIPELINE') return {};
  if (kind === 'APPROVAL') {
    return {
      approverIds: [],
      approvalTimeoutSeconds: 3600,
      approvalTimeoutAction: 'FAIL',
    };
  }
  return {
    channelId: references.channels[0]?.id,
    templateId: 'PIPELINE_RUN_RESULT',
    variables: {},
  };
}

function defaultTimeout(kind: PipelineStageKind): number {
  switch (kind) {
    case 'BUILD':
      return 2100;
    case 'SCRIPT':
      return 60;
    case 'RELEASE':
    case 'PIPELINE':
      return 3600;
    case 'NOTIFY':
      return 60;
    case 'APPROVAL':
      return 3600;
  }
}

function normalizeConfig(stage: PipelineStageWrite): PipelineStageConfig {
  const config = stage.config;
  if (stage.kind === 'BUILD' && !config.buildConfigId) throw new Error(t('pipelines.buildConfig'));
  if (
    stage.kind === 'SCRIPT' &&
    (!config.scriptId || (!config.agentId && !config.agentIds?.length))
  )
    throw new Error(`${t('pipelines.script')} / ${t('pipelines.agent')}`);
  if (
    stage.kind === 'RELEASE' &&
    (!(config.upstreamStageKeys?.length || config.upstreamStageKey) || !config.targets?.length)
  )
    throw new Error(`${t('pipelines.upstream')} / ${t('pipelines.targets')}`);
  if (stage.kind === 'NOTIFY' && (!config.channelId || !config.templateId))
    throw new Error(`${t('pipelines.channel')} / ${t('pipelines.template')}`);
  if (stage.kind === 'APPROVAL' && (!config.approverIds?.length || !config.approvalTimeoutSeconds))
    throw new Error(`${t('pipelines.approverIds')} / ${t('pipelines.approvalTimeout')}`);
  return config;
}
