import {
  CopyOutlined,
  DeleteOutlined,
  DownloadOutlined,
  EditOutlined,
  PlayCircleOutlined,
  PlusOutlined,
  ReloadOutlined,
  RedoOutlined,
  UndoOutlined,
  UploadOutlined,
} from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Descriptions,
  Empty,
  Input,
  Modal,
  Pagination,
  Popconfirm,
  Select,
  Space,
  Switch,
  Table,
  Tag,
  Typography,
} from 'antd';
import { useCallback, useEffect, useState } from 'react';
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
  startPipeline,
  updatePipeline,
  type Agent,
  type AlertChannelView,
  type BuildConfigView,
  type Page,
  type PipelineDefinitionSummaryView,
  type PipelineDefinitionView,
  type PipelineFailurePolicy,
  type PipelineRunIf,
  type PipelineRunStatus,
  type PipelineRunSummaryView,
  type PipelineStageConfig,
  type PipelineStageKind,
  type PipelineStageWrite,
  type PipelineTemplateSummaryView,
  type PipelineWrite,
  type ScriptView,
} from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import { t } from '../i18n/i18n';
import { useLiveRefresh } from '../hooks/useLiveRefresh';
import { useHashRoute } from '../hooks/useHashRoute';
import { Can } from '../permissions/PermissionProvider';
import { PipelineChains } from './pipeline/PipelineChains';
import { PipelineGraphEditor } from './pipeline/PipelineGraphEditor';
import { PipelineRevisionPanel } from './pipeline/PipelineRevisionPanel';
import { PipelineRunDetail } from './pipeline/PipelineRunDetail';
import { PipelineStatusTag } from './pipeline/PipelineStatusTag';
import { PipelineTemplates } from './pipeline/PipelineTemplates';
import { PipelineTriggers } from './pipeline/PipelineTriggers';
import { cloneStagesForInsertion } from './pipeline/graphModel';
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
  const runRoute = segments[1] === 'runs';
  const templateRoute = segments[1] === 'templates';
  const definitionId = runRoute ? (segments[2] ?? null) : (segments[1] ?? null);
  const runId = runRoute ? (segments[3] ?? null) : null;
  if (templateRoute) {
    return (
      <PipelineTemplates
        report={props.report}
        onBack={() => navigate('')}
        onOpenDefinition={(id) => navigate(id)}
      />
    );
  }
  if (definitionId && runId) {
    return (
      <PipelineRunDetail
        runId={runId}
        definitionId={definitionId}
        report={props.report}
        onBack={() => navigate(definitionId)}
      />
    );
  }
  if (definitionId) {
    return (
      <PipelineDefinitionDetail
        id={definitionId}
        report={props.report}
        onBack={() => navigate('')}
        onOpen={(id) => navigate(id)}
        onRun={(id) => navigate(`runs/${definitionId}/${id}`)}
      />
    );
  }
  return (
    <PipelineList
      report={props.report}
      onOpen={(id) => navigate(id)}
      onOpenTemplates={() => navigate('templates')}
    />
  );
}

function PipelineList(props: {
  report: Reporter;
  onOpen: (id: string) => void;
  onOpenTemplates: () => void;
}) {
  const onReadFailure = props.report('pipeline-list');
  const onWriteFailure = props.report('pipeline-write');
  const [page, setPage] = useState<Page<PipelineDefinitionSummaryView> | null>(null);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(DEFAULT_PAGE_SIZE);
  const [name, setName] = useState('');
  const [loading, setLoading] = useState(true);
  const [editor, setEditor] = useState<PipelineDefinitionView | 'new' | null>(null);
  const [copying, setCopying] = useState<PipelineDefinitionSummaryView | null>(null);
  const [copyName, setCopyName] = useState('');
  const [busy, setBusy] = useState<string | null>(null);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listPipelines(current, size, name || undefined);
    if (isFailure(answer)) {
      onReadFailure(answer);
      setPage(null);
    } else {
      setPage(answer);
      onReadFailure(null);
    }
    setLoading(false);
    return !isFailure(answer);
  }, [current, size, name, onReadFailure]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reload);

  const run = async (id: string) => {
    setBusy(id);
    const answer = await startPipeline(id);
    setBusy(null);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    props.onOpen(`runs/${id}/${answer.id}`);
  };

  const remove = async (id: string) => {
    setBusy(id);
    const answer = await deletePipeline(id);
    setBusy(null);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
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
      render: (_: unknown, row: PipelineDefinitionSummaryView) => (
        <Space wrap>
          <Can action="READ_PIPELINE_DETAILS">
            <Button onClick={() => props.onOpen(row.id)}>{t('common.detail')}</Button>
          </Can>
          <Can action="MANAGE_PIPELINES">
            <Button
              type="primary"
              icon={<PlayCircleOutlined />}
              loading={busy === row.id}
              disabled={!row.enabled}
              onClick={() => void run(row.id)}
            >
              {t('pipelines.run')}
            </Button>
            <Button
              icon={<EditOutlined />}
              aria-label={t('pipelines.edit')}
              onClick={() =>
                void getPipeline(row.id).then((answer) => {
                  if (!isFailure(answer)) setEditor(answer);
                })
              }
            />
            <Button
              icon={<CopyOutlined />}
              aria-label={t('pipelines.copy')}
              onClick={() => {
                setCopying(row);
                setCopyName(`${row.name}-copy`);
              }}
            />
            <Popconfirm title={`${t('pipelines.delete')}?`} onConfirm={() => void remove(row.id)}>
              <Button
                danger
                icon={<DeleteOutlined />}
                aria-label={t('pipelines.delete')}
                loading={busy === row.id}
              />
            </Popconfirm>
          </Can>
        </Space>
      ),
    },
  ];

  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <Space wrap>
          <Typography.Title level={3}>{t('pipelines.title')}</Typography.Title>
          <Can action="MANAGE_PIPELINES">
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditor('new')}>
              {t('pipelines.create')}
            </Button>
          </Can>
          <Can action="READ_PIPELINE_DETAILS">
            <Button onClick={props.onOpenTemplates}>{t('pipelines.templates.title')}</Button>
          </Can>
          <Input.Search
            allowClear
            placeholder={t('common.name')}
            value={name}
            onChange={(event) => setName(event.target.value)}
            onSearch={() => void refresh()}
          />
          <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void refresh()} />
        </Space>
        {page && page.records.length === 0 ? <Empty description={t('pipelines.empty')} /> : null}
        <Table
          rowKey="id"
          loading={loading}
          dataSource={page?.records ?? []}
          columns={columns}
          pagination={false}
        />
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
    let good = true;
    if (isFailure(definitionAnswer)) {
      onReadFailure(definitionAnswer);
      good = false;
    } else setDefinition(definitionAnswer);
    if (isFailure(historyAnswer)) {
      onReadFailure(historyAnswer);
      good = false;
    } else {
      setHistory(historyAnswer.records);
    }
    if (good) onReadFailure(null);
    setLoading(false);
    return good;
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
            <Button
              type="primary"
              icon={<PlayCircleOutlined />}
              loading={busy}
              onClick={() => void run()}
            >
              {t('pipelines.run')}
            </Button>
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
  onCancel: () => void;
  onSaved: () => void;
  report: Reporter;
}) {
  const onWriteFailure = props.report('pipeline-write');
  const initialDraft = {
    name: props.initial?.name ?? '',
    description: props.initial?.description ?? '',
    enabled: props.initial?.enabled ?? true,
    stages: props.initial?.stages.map((stage) => ({ ...stage, config: { ...stage.config } })) ?? [
      newStage(),
    ],
  };
  const history = useHistoryState(initialDraft);
  const draft = history.value;
  const { name, description, enabled, stages } = draft;
  const [selectedStageKey, setSelectedStageKey] = useState<string | null>(null);
  const [templates, setTemplates] = useState<PipelineTemplateSummaryView[]>([]);
  const [selectedTemplateId, setSelectedTemplateId] = useState<string | null>(null);
  const [references, setReferences] = useState<References>({
    builds: [],
    scripts: [],
    agents: [],
    channels: [],
  });
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    void Promise.all([
      listBuildConfigs(1, 200),
      listScripts(1, 200),
      listAgents(1, 200),
      listAlertChannels(1, 200),
    ]).then(([builds, scripts, agents, channels]) => {
      if ([builds, scripts, agents, channels].every((answer) => !isFailure(answer))) {
        setReferences({
          builds: (builds as Page<BuildConfigView>).records,
          scripts: (scripts as Page<ScriptView>).records,
          agents: (agents as Page<Agent>).records,
          channels: (channels as Page<AlertChannelView>).records,
        });
      }
    });
  }, []);

  useEffect(() => {
    void listPipelineTemplates(1, 200).then((answer) => {
      if (!isFailure(answer) && answer && Array.isArray(answer.records))
        setTemplates(answer.records);
    });
  }, []);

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

  const setStages = (
    next: PipelineStageWrite[] | ((rows: PipelineStageWrite[]) => PipelineStageWrite[]),
  ) => {
    history.update((current) => ({
      ...current,
      stages: typeof next === 'function' ? next(current.stages) : next,
    }));
  };

  const patchDraft = (patch: Partial<typeof draft>) => {
    history.update((current) => ({ ...current, ...patch }));
  };

  const insertTemplate = async () => {
    if (!selectedTemplateId) return;
    const answer = await getPipelineTemplate(selectedTemplateId);
    if (isFailure(answer)) return onWriteFailure(answer);
    const reserved = new Set(stages.map((stage) => stage.stageKey));
    const inserted = cloneStagesForInsertion(answer.stages, reserved);
    setStages((rows) => [
      ...rows,
      ...inserted.map((stage, index) => ({ ...stage, positionIndex: rows.length + index })),
    ]);
    setSelectedTemplateId(null);
  };

  const save = async () => {
    setError(null);
    try {
      const body: PipelineWrite = {
        name,
        description,
        enabled,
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
        </Space>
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
        <PipelineGraphEditor stages={stages} onChange={setStages} onInspect={setSelectedStageKey} />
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
  const [text, setText] = useState(JSON.stringify(props.value ?? {}, null, 2));
  useEffect(() => setText(JSON.stringify(props.value ?? {}, null, 2)), [props.value]);
  return (
    <>
      <Typography.Text>{props.label}</Typography.Text>
      <Input.TextArea
        aria-label={props.label}
        value={text}
        onChange={(event) => {
          setText(event.target.value);
          try {
            const value = JSON.parse(event.target.value) as unknown;
            if (value && typeof value === 'object' && !Array.isArray(value)) {
              props.onChange(value as Record<string, string>);
            }
          } catch {
            // The save path reports malformed JSON below.
          }
        }}
      />
    </>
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
