import { DeleteOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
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
  Typography,
} from 'antd';
import { useCallback, useEffect, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  createPipelineTemplate,
  deletePipelineTemplate,
  getPipelineTemplate,
  instantiatePipelineTemplate,
  isFailure,
  listPipelineTemplates,
  updatePipelineTemplate,
  type Page,
  type PipelineStageWrite,
  type PipelineTemplateSummaryView,
  type PipelineTemplateView,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { t } from '../../i18n/i18n';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { Can } from '../../permissions/PermissionProvider';

export function PipelineTemplates(props: {
  report: Reporter;
  onBack: () => void;
  onOpenDefinition: (id: string) => void;
}) {
  const onReadFailure = props.report('pipeline-templates-read');
  const onWriteFailure = props.report('pipeline-templates-write');
  const [page, setPage] = useState<Page<PipelineTemplateSummaryView> | null>(null);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(DEFAULT_PAGE_SIZE);
  const [name, setName] = useState('');
  const [loading, setLoading] = useState(true);
  const [editor, setEditor] = useState<PipelineTemplateView | 'new' | null>(null);
  const [instantiating, setInstantiating] = useState<PipelineTemplateSummaryView | null>(null);
  const [instanceName, setInstanceName] = useState('');
  const [busy, setBusy] = useState<string | null>(null);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listPipelineTemplates(current, size, name || undefined);
    if (isFailure(answer)) {
      setPage(null);
      onReadFailure(answer);
    } else {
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

  const instantiate = async () => {
    if (!instantiating) return;
    setBusy(instantiating.id);
    const answer = await instantiatePipelineTemplate(instantiating.id, instanceName);
    setBusy(null);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    setInstantiating(null);
    props.onOpenDefinition(answer.id);
  };

  const columns = [
    { title: t('common.name'), dataIndex: 'name', key: 'name' },
    { title: t('common.version'), dataIndex: 'templateVersion', key: 'templateVersion' },
    { title: t('pipelines.description'), dataIndex: 'description', key: 'description' },
    {
      title: t('common.actions'),
      key: 'actions',
      render: (_: unknown, row: PipelineTemplateSummaryView) => (
        <Space wrap>
          <Can action="READ_PIPELINE_DETAILS">
            <Button
              onClick={() =>
                void getPipelineTemplate(row.id).then((answer) => {
                  if (!isFailure(answer)) setEditor(answer);
                })
              }
            >
              {t('common.detail')}
            </Button>
          </Can>
          <Can action="MANAGE_PIPELINES">
            <Button
              type="primary"
              onClick={() => {
                setInstantiating(row);
                setInstanceName(`${row.name}-instance`);
              }}
            >
              {t('pipelines.templates.instantiate')}
            </Button>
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
          <Button onClick={props.onBack}>← {t('pipelines.title')}</Button>
          <Typography.Title level={3}>{t('pipelines.templates.title')}</Typography.Title>
          <Can action="MANAGE_PIPELINES">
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
      <Modal
        title={t('pipelines.templates.instantiate')}
        open={instantiating != null}
        onOk={() => void instantiate()}
        confirmLoading={busy != null}
        onCancel={() => setInstantiating(null)}
      >
        <Input
          value={instanceName}
          onChange={(event) => setInstanceName(event.target.value)}
          placeholder={t('common.name')}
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
