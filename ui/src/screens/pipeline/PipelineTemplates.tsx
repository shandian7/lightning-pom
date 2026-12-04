import {
  ArrowLeftOutlined,
  DeleteOutlined,
  PlusOutlined,
  ReloadOutlined,
  ShareAltOutlined,
} from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Collapse,
  Empty,
  Input,
  Modal,
  Pagination,
  Popconfirm,
  Select,
  Space,
  Tag,
  Typography,
} from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  deletePipelineTemplate,
  getPipelineTemplate,
  instantiatePipelineTemplate,
  isFailure,
  listAgents,
  listAlertChannels,
  listAssets,
  listBuildConfigs,
  listMembers,
  listPipelineTemplates,
  listPipelines,
  listScripts,
  type Agent,
  type AlertChannelView,
  type AssetView,
  type BuildConfigView,
  type Failure,
  type Member,
  type Page,
  type PipelineDefinitionSummaryView,
  type ScriptView,
  type PipelineTemplatePortableView,
  type PipelineTemplateResourceBinding,
  type PipelineTemplateResourceType,
  type PipelineTemplateSummaryView,
  type PipelineTemplateView,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { Can } from '../../permissions/PermissionProvider';
import { PipelineTemplateEditorDialog } from './PipelineTemplateStages';
import { PipelineTemplateShares, ShareTemplateModal } from './PipelineTemplateShares';
import { bindingResourceTypeKey } from './i18n/labels';

type BindingSlot = { placeholder: string; resourceType: PipelineTemplateResourceType };

/** The tenant's own catalogues behind the binding slots. Every slot that names one of these types offers a
 *  picker; only a slot with no readable catalogue (a secret outside this deployment's model) degrades to an
 *  id input. */
type BindingCatalog = {
  builds: BuildConfigView[];
  scripts: ScriptView[];
  agents: Agent[];
  channels: AlertChannelView[];
  assets: AssetView[];
  // The stage editor's pickers ride along with the binding catalogues: both read the same tenant
  // resources, and one mount-time pass keeps the two from drifting.
  members: Member[];
  membersFailed: boolean;
  pipelines: PipelineDefinitionSummaryView[];
};

const EMPTY_CATALOG: BindingCatalog = {
  builds: [],
  scripts: [],
  agents: [],
  channels: [],
  assets: [],
  members: [],
  membersFailed: false,
  pipelines: [],
};

function optionsFor(
  catalog: BindingCatalog,
  resourceType: PipelineTemplateResourceType,
): Array<{ value: string; label: string }> {
  switch (resourceType) {
    case 'BUILD_CONFIG':
      return catalog.builds.map((build) => ({ value: build.id, label: build.name }));
    case 'SCRIPT':
      return catalog.scripts.map((script) => ({ value: script.id, label: script.name }));
    case 'AGENT':
      return catalog.agents.map((agent) => ({ value: agent.id, label: agent.name }));
    case 'CHANNEL':
      return catalog.channels.map((channel) => ({ value: channel.id, label: channel.name }));
    default:
      return catalog.assets.map((asset) => ({
        value: asset.id,
        label: `${asset.name} (${asset.host})`,
      }));
  }
}

function resourceTypeOf(placeholder: string): PipelineTemplateResourceType {
  if (placeholder.startsWith('{{secret:')) return 'SECRET';
  if (placeholder.includes('.buildConfigId')) return 'BUILD_CONFIG';
  if (
    placeholder.includes('.scriptId') ||
    placeholder.includes('.preScriptId') ||
    placeholder.includes('.postScriptId')
  ) {
    return 'SCRIPT';
  }
  if (
    placeholder.includes('.agentId') ||
    placeholder.includes('.agentIds.') ||
    placeholder.includes('.targets.')
  ) {
    return 'AGENT';
  }
  return 'CHANNEL';
}

function bindingSlots(view: PipelineTemplatePortableView | null): BindingSlot[] {
  if (!view) return [];
  const placeholders = new Set<string>();
  for (const stage of view.stages) {
    const config = stage.config;
    for (const value of [
      config.buildConfigId,
      config.scriptId,
      config.agentId,
      config.preScriptId,
      config.postScriptId,
      config.channelId,
      ...(config.agentIds ?? []),
      ...(config.targets ?? []).map((target) => target.agentId),
      ...Object.values(config.secretRefs ?? {}),
    ]) {
      if (value) placeholders.add(value);
    }
  }
  return [...placeholders].map((placeholder) => ({
    placeholder,
    resourceType: resourceTypeOf(placeholder),
  }));
}

export function PipelineTemplates(props: {
  report: Reporter;
  onBack: () => void;
  onOpenDefinition: (id: string) => void;
}) {
  const onReadFailure = props.report('pipeline-templates-read');
  const onWriteFailure = props.report('pipeline-templates-write');
  const [readFailures, setReadFailures] = useState<{ list?: Failure; template?: Failure }>({});
  const retryOpenRef = useRef<(() => void) | null>(null);
  const [page, setPage] = useState<Page<PipelineTemplateSummaryView> | null>(null);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(DEFAULT_PAGE_SIZE);
  const [name, setName] = useState('');
  const [loading, setLoading] = useState(true);
  const [editor, setEditor] = useState<PipelineTemplateView | 'new' | null>(null);
  const [portable, setPortable] = useState<PipelineTemplatePortableView | null>(null);
  const [instantiating, setInstantiating] = useState<PipelineTemplateSummaryView | null>(null);
  const [instantiatingPortable, setInstantiatingPortable] =
    useState<PipelineTemplatePortableView | null>(null);
  const [sharing, setSharing] = useState<PipelineTemplateSummaryView | null>(null);
  const [instanceName, setInstanceName] = useState('');
  const [bindingValues, setBindingValues] = useState<Record<string, string>>({});
  // The catalogues behind the binding slots; each read degrades to an empty picker on its own.
  const [bindingCatalog, setBindingCatalog] = useState<BindingCatalog>(EMPTY_CATALOG);
  const [parameterJson, setParameterJson] = useState('{}');
  const [formError, setFormError] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listPipelineTemplates(current, size, name || undefined);
    if (isFailure(answer)) {
      setReadFailures((current) => ({ ...current, list: answer }));
      onReadFailure(escalatedFailure([answer]));
    } else {
      setReadFailures((current) => {
        if (current.list === undefined) {
          return current;
        }
        const next = { ...current };
        delete next.list;
        return next;
      });
      setPage(answer);
      onReadFailure(null);
    }
    setLoading(false);
    return !isFailure(answer);
  }, [current, size, name, onReadFailure]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reload);

  useEffect(() => {
    let alive = true;
    void Promise.all([
      listBuildConfigs(1, 200),
      listScripts(1, 200),
      listAgents(1, 200),
      listAlertChannels(1, 200),
      listAssets(1, 200),
      listMembers(1, 200),
      listPipelines(1, 200),
    ]).then(([builds, scripts, agents, channels, assets, members, pipelines]) => {
      if (!alive) return;
      setBindingCatalog({
        builds: isFailure(builds) ? [] : builds.records,
        scripts: isFailure(scripts) ? [] : scripts.records,
        agents: isFailure(agents) ? [] : agents.records,
        channels: isFailure(channels) ? [] : channels.records,
        assets: isFailure(assets) ? [] : assets.records,
        members: isFailure(members) ? [] : members.records,
        membersFailed: isFailure(members),
        pipelines: isFailure(pipelines) ? [] : pipelines.records,
      });
    });
    return () => {
      alive = false;
    };
  }, []);

  // refresh's identity is stable across a filter or page change; those parameters change the request, so
  // they stand in as the effect's signal.
  useEffect(() => {
    void refresh();
  }, [refresh, current, size, name]);

  const remove = async (id: string) => {
    setBusy(id);
    const answer = await deletePipelineTemplate(id);
    setBusy(null);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    void refresh();
  };

  const openTemplate = async (row: PipelineTemplateSummaryView) => {
    const answer = await getPipelineTemplate(row.id);
    if (isFailure(answer)) {
      retryOpenRef.current = () => void openTemplate(row);
      setReadFailures((current) => ({ ...current, template: answer }));
      onReadFailure(escalatedFailure([answer]));
      return;
    }
    setReadFailures((current) => {
      if (current.template === undefined) {
        return current;
      }
      const next = { ...current };
      delete next.template;
      return next;
    });
    onReadFailure(null);
    if (row.shared) setPortable(answer as PipelineTemplatePortableView);
    else setEditor(answer as PipelineTemplateView);
  };

  const openInstantiate = async (row: PipelineTemplateSummaryView) => {
    setInstantiating(row);
    setInstanceName(`${row.name}-instance`);
    setBindingValues({});
    setParameterJson('{}');
    setFormError(null);
    setInstantiatingPortable(null);
    if (!row.shared) return;
    setBusy(row.id);
    const answer = await getPipelineTemplate(row.id);
    setBusy(null);
    if (isFailure(answer)) {
      setInstantiating(null);
      retryOpenRef.current = () => void openInstantiate(row);
      setReadFailures((current) => ({ ...current, template: answer }));
      onReadFailure(escalatedFailure([answer]));
      return;
    }
    setReadFailures((current) => {
      if (current.template === undefined) {
        return current;
      }
      const next = { ...current };
      delete next.template;
      return next;
    });
    onReadFailure(null);
    setInstantiatingPortable(answer as PipelineTemplatePortableView);
  };

  const instantiate = async () => {
    if (!instantiating) return;
    const slots = bindingSlots(instantiatingPortable);
    const missing = slots.filter((slot) => !bindingValues[slot.placeholder]?.trim());
    if (missing.length > 0) {
      setFormError(t('pipelines.templates.bindingRequired'));
      return;
    }
    let parameterValues: Record<string, unknown>;
    try {
      const parsed: unknown = JSON.parse(parameterJson);
      if (parsed == null || Array.isArray(parsed) || typeof parsed !== 'object') {
        throw new Error('parameters must be an object');
      }
      parameterValues = parsed as Record<string, unknown>;
    } catch {
      setFormError(t('pipelines.templates.parametersInvalid'));
      return;
    }
    const resourceBindings: PipelineTemplateResourceBinding[] = slots.map((slot) => ({
      ...slot,
      resourceId: (bindingValues[slot.placeholder] ?? '').trim(),
    }));
    setBusy(instantiating.id);
    const answer = await instantiatePipelineTemplate(
      instantiating.id,
      instanceName,
      true,
      resourceBindings,
      parameterValues,
    );
    setBusy(null);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    setInstantiating(null);
    setInstantiatingPortable(null);
    props.onOpenDefinition(answer.id);
  };

  const columns = [
    { title: t('common.name'), dataIndex: 'name', key: 'name' },
    { title: t('common.version'), dataIndex: 'templateVersion', key: 'templateVersion' },
    { title: t('pipelines.description'), dataIndex: 'description', key: 'description' },
    {
      title: t('pipelines.templates.origin'),
      key: 'origin',
      render: (_: unknown, row: PipelineTemplateSummaryView) =>
        row.shared ? <Tag color="blue">{t('pipelines.templates.shared')}</Tag> : '—',
    },
    {
      title: t('common.actions'),
      key: 'actions',
      render: (_: unknown, row: PipelineTemplateSummaryView) => (
        <Space wrap>
          <Can action="READ_PIPELINE_DETAILS">
            <Button onClick={() => void openTemplate(row)}>{t('common.detail')}</Button>
          </Can>
          <Can action="MANAGE_PIPELINE_TEMPLATES">
            <Button
              type="primary"
              loading={busy === row.id}
              onClick={() => void openInstantiate(row)}
            >
              {t('pipelines.templates.instantiate')}
            </Button>
            {!row.shared ? (
              <>
                <Button
                  icon={<ShareAltOutlined />}
                  aria-label={t('pipelines.shares.share')}
                  onClick={() => setSharing(row)}
                />
                <Popconfirm
                  title={t('pipelines.deleteNamedConfirm', { name: row.name })}
                  onConfirm={() => void remove(row.id)}
                >
                  <Button
                    danger
                    icon={<DeleteOutlined />}
                    aria-label={t('pipelines.delete')}
                    loading={busy === row.id}
                  />
                </Popconfirm>
              </>
            ) : null}
          </Can>
        </Space>
      ),
    },
  ];

  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <InlineFailures
          failures={[readFailures.list, readFailures.template]}
          onRetry={() => {
            retryOpenRef.current?.();
            void refresh();
          }}
        />
        <Space wrap>
          <Button icon={<ArrowLeftOutlined aria-hidden="true" />} onClick={props.onBack}>
            {t('pipelines.title')}
          </Button>
          <Typography.Title level={3}>{t('pipelines.templates.title')}</Typography.Title>
          <Can action="MANAGE_PIPELINE_TEMPLATES">
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditor('new')}>
              {t('pipelines.templates.create')}
            </Button>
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
        <ReadableTable
          tableId="pipelines-templates"
          rowKey="id"
          loading={loading}
          reading={page?.records ?? null}
          unreadText={<Empty description={t('pipelines.templates.unread')} />}
          emptyText={<Empty description={t('pipelines.templates.empty')} />}
          columns={columns}
          pagination={false}
          toolbarExtra={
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
          }
        />
        <Space>
          <span>{lastReadAt?.toLocaleString() ?? ''}</span>
          {stale ? (
            <Alert
              type="warning"
              title={t('common.readStale', { at: lastReadAt?.toLocaleString() ?? '' })}
            />
          ) : null}
        </Space>
      </Space>
      {editor ? (
        <PipelineTemplateEditorDialog
          initial={editor === 'new' ? null : editor}
          references={{
            builds: bindingCatalog.builds,
            scripts: bindingCatalog.scripts,
            agents: bindingCatalog.agents,
            channels: bindingCatalog.channels,
            members: bindingCatalog.members,
            membersFailed: bindingCatalog.membersFailed,
            pipelines: bindingCatalog.pipelines,
            assets: bindingCatalog.assets,
          }}
          onCancel={() => setEditor(null)}
          onSaved={() => {
            setEditor(null);
            void refresh();
          }}
          report={props.report}
        />
      ) : null}
      <PipelineTemplateShares report={props.report} />
      {sharing ? (
        <ShareTemplateModal
          template={sharing}
          onClose={() => setSharing(null)}
          onDone={() => {
            setSharing(null);
            void refresh();
          }}
          report={props.report}
        />
      ) : null}
      <Modal
        title={t('pipelines.templates.instantiate')}
        open={instantiating != null}
        onOk={() => void instantiate()}
        confirmLoading={busy != null}
        okButtonProps={{
          disabled:
            instanceName.trim().length === 0 || (instantiating?.shared && !instantiatingPortable),
        }}
        onCancel={() => {
          setInstantiating(null);
          setInstantiatingPortable(null);
        }}
      >
        <Space orientation="vertical" size={12} style={{ width: '100%' }}>
          {formError ? <Alert type="error" title={formError} /> : null}
          <Input
            value={instanceName}
            onChange={(event) => setInstanceName(event.target.value)}
            placeholder={t('common.name')}
          />
          {instantiating?.shared ? (
            <>
              <Alert type="info" title={t('pipelines.templates.portableHint')} />
              {instantiatingPortable ? (
                <Space orientation="vertical" size={12} style={{ width: '100%' }}>
                  <Typography.Text strong>{t('pipelines.templates.bindingLabel')}</Typography.Text>
                  {bindingSlots(instantiatingPortable).map((slot) => (
                    <Space key={slot.placeholder} orientation="vertical" style={{ width: '100%' }}>
                      <Space wrap size={8}>
                        <Typography.Text code>{slot.placeholder}</Typography.Text>
                        <Tag>{t(bindingResourceTypeKey(slot.resourceType))}</Tag>
                      </Space>
                      {/* A slot binds to one of this tenant's own resources, so it offers a picker by name
                          instead of asking for an id to be copied from somewhere else. */}
                      <Select
                        value={bindingValues[slot.placeholder] || undefined}
                        onChange={(value) =>
                          setBindingValues((values) => ({
                            ...values,
                            [slot.placeholder]: value,
                          }))
                        }
                        options={optionsFor(bindingCatalog, slot.resourceType)}
                        placeholder={t('pipelines.binding.uuidHint')}
                        aria-label={slot.placeholder}
                        showSearch
                        popupMatchSelectWidth={false}
                        style={{ width: '100%' }}
                      />
                    </Space>
                  ))}
                </Space>
              ) : (
                <Typography.Text>{t('pipelines.templates.loadingPortable')}</Typography.Text>
              )}
              <Input.TextArea
                value={parameterJson}
                onChange={(event) => setParameterJson(event.target.value)}
                aria-label={t('pipelines.templates.parameterValues')}
                autoSize={{ minRows: 3, maxRows: 8 }}
              />
            </>
          ) : null}
        </Space>
      </Modal>
      <Modal
        title={t('pipelines.templates.portable')}
        open={portable != null}
        footer={<Button onClick={() => setPortable(null)}>{t('common.close')}</Button>}
        onCancel={() => setPortable(null)}
        width={760}
      >
        <Space orientation="vertical" size={12} style={{ width: '100%' }}>
          {portable ? (
            <>
              <Typography.Text>
                {t('pipelines.templates.portableSummary', {
                  stages: portable.stages.length,
                  slots: bindingSlots(portable).length,
                })}
              </Typography.Text>
              <ReadableTable
                tableUi={false}
                size="small"
                rowKey="placeholder"
                reading={bindingSlots(portable)}
                emptyText={<Empty description={t('pipelines.templates.bindingsEmpty')} />}
                pagination={false}
                columns={[
                  {
                    title: t('common.name'),
                    dataIndex: 'placeholder',
                    render: (value: string) => <Typography.Text code>{value}</Typography.Text>,
                  },
                  {
                    title: t('pipelines.field.kindLabel'),
                    dataIndex: 'resourceType',
                    render: (value: PipelineTemplateResourceType) =>
                      t(bindingResourceTypeKey(value)),
                  },
                ]}
              />
            </>
          ) : null}
          <Collapse
            size="small"
            items={[
              {
                key: 'json',
                label: t('pipelines.orchestration.jsonDetails'),
                children: (
                  <Input.TextArea
                    value={JSON.stringify(portable, null, 2)}
                    readOnly
                    autoSize={{ minRows: 8, maxRows: 20 }}
                    aria-label={t('pipelines.templates.portable')}
                  />
                ),
              },
            ]}
          />
        </Space>
      </Modal>
    </Card>
  );
}
