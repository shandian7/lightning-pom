import { DeleteOutlined, PlusOutlined, ReloadOutlined, ShareAltOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Empty,
  Input,
  Modal,
  Pagination,
  Popconfirm,
  Space,
  Table,
  Tag,
  Typography,
} from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  createPipelineTemplate,
  deletePipelineTemplate,
  getPipelineTemplate,
  instantiatePipelineTemplate,
  isFailure,
  listPipelineTemplates,
  updatePipelineTemplate,
  type Failure,
  type Page,
  type PipelineStageWrite,
  type PipelineTemplatePortableView,
  type PipelineTemplateResourceBinding,
  type PipelineTemplateResourceType,
  type PipelineTemplateSummaryView,
  type PipelineTemplateView,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { Can } from '../../permissions/PermissionProvider';
import { PipelineTemplateShares, ShareTemplateModal } from './PipelineTemplateShares';

type BindingSlot = { placeholder: string; resourceType: PipelineTemplateResourceType };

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
    void refresh();
  }, [refresh]);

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
                <Button icon={<ShareAltOutlined />} onClick={() => setSharing(row)} />
                <Popconfirm
                  title={`${t('pipelines.delete')}?`}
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
          <Button onClick={props.onBack}>← {t('pipelines.title')}</Button>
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
        {page && page.records.length === 0 ? (
          <Empty description={t('pipelines.templates.empty')} />
        ) : null}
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
            <Alert
              type="warning"
              title={t('common.readStale', { at: lastReadAt?.toLocaleString() ?? '' })}
            />
          ) : null}
        </Space>
      </Space>
      {editor ? (
        <PipelineTemplateEditor
          initial={editor === 'new' ? null : editor}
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
                bindingSlots(instantiatingPortable).map((slot) => (
                  <Space key={slot.placeholder} orientation="vertical" style={{ width: '100%' }}>
                    <Typography.Text code>{slot.placeholder}</Typography.Text>
                    <Input
                      value={bindingValues[slot.placeholder] ?? ''}
                      onChange={(event) =>
                        setBindingValues((values) => ({
                          ...values,
                          [slot.placeholder]: event.target.value,
                        }))
                      }
                      placeholder={`${slot.resourceType} UUID`}
                      aria-label={slot.placeholder}
                    />
                  </Space>
                ))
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
        <Input.TextArea
          value={JSON.stringify(portable, null, 2)}
          readOnly
          autoSize={{ minRows: 12, maxRows: 30 }}
          aria-label={t('pipelines.templates.portable')}
        />
      </Modal>
    </Card>
  );
}

function PipelineTemplateEditor(props: {
  initial: PipelineTemplateView | null;
  onCancel: () => void;
  onSaved: () => void;
  report: Reporter;
}) {
  const onWriteFailure = props.report('pipeline-templates-write');
  const [name, setName] = useState(props.initial?.name ?? '');
  const [description, setDescription] = useState(props.initial?.description ?? '');
  const [stagesJson, setStagesJson] = useState(
    JSON.stringify(props.initial?.stages ?? [], null, 2),
  );
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const save = async () => {
    setBusy(true);
    setError(null);
    try {
      const parsed: unknown = JSON.parse(stagesJson);
      if (!Array.isArray(parsed)) throw new Error('stages must be an array');
      const body = { name, description, stages: parsed as PipelineStageWrite[] };
      const answer = props.initial
        ? await updatePipelineTemplate(props.initial.id, {
            ...body,
            expectedVersion: props.initial.templateVersion,
          })
        : await createPipelineTemplate(body);
      if (isFailure(answer)) {
        onWriteFailure(answer);
      } else {
        onWriteFailure(null);
        props.onSaved();
      }
    } catch (invalid) {
      setError(invalid instanceof Error ? invalid.message : String(invalid));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal
      title={props.initial ? t('pipelines.edit') : t('pipelines.templates.create')}
      open
      width={760}
      onOk={() => void save()}
      onCancel={props.onCancel}
      confirmLoading={busy}
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        {error ? <Alert type="error" title={error} /> : null}
        <Input
          value={name}
          onChange={(event) => setName(event.target.value)}
          placeholder={t('common.name')}
        />
        <Input.TextArea
          value={description}
          onChange={(event) => setDescription(event.target.value)}
          placeholder={t('pipelines.description')}
          autoSize={{ minRows: 2, maxRows: 4 }}
        />
        <Input.TextArea
          value={stagesJson}
          onChange={(event) => setStagesJson(event.target.value)}
          autoSize={{ minRows: 12, maxRows: 24 }}
          aria-label={t('pipelines.stages')}
        />
      </Space>
    </Modal>
  );
}
