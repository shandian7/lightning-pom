import { DeleteOutlined, EditOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import {
  Button,
  Card,
  Empty,
  Input,
  InputNumber,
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
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  createPipelineChain,
  deletePipelineChain,
  isFailure,
  listPipelines,
  listPipelineChains,
  updatePipelineChain,
  type Page,
  type PipelineChainOnBusy,
  type PipelineChainOnStatus,
  type PipelineChainView,
  type PipelineChainWrite,
  type PipelineDefinitionSummaryView,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';

const STATUSES: PipelineChainOnStatus[] = [
  'SUCCEEDED',
  'FAILED',
  'PARTIAL',
  'ABNORMAL',
  'CANCELLED',
  'ANY',
];

export function PipelineChains(props: { definitionId: string; report: Reporter }) {
  const onReadFailure = props.report('pipeline-chains-read');
  const onWriteFailure = props.report('pipeline-chains-write');
  const onReadFailureRef = useRef(onReadFailure);
  onReadFailureRef.current = onReadFailure;
  const [page, setPage] = useState<Page<PipelineChainView> | null>(null);
  const [definitions, setDefinitions] = useState<PipelineDefinitionSummaryView[]>([]);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(10);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [editing, setEditing] = useState<PipelineChainView | 'new' | null>(null);
  const [downstreamDefinitionId, setDownstreamDefinitionId] = useState<string | undefined>();
  const [onStatus, setOnStatus] = useState<PipelineChainOnStatus>('SUCCEEDED');
  const [whenExpression, setWhenExpression] = useState('');
  const [onBusy, setOnBusy] = useState<PipelineChainOnBusy>('SKIP');
  const [queueTtlSeconds, setQueueTtlSeconds] = useState(3600);
  const [enabled, setEnabled] = useState(true);
  const [parameterMapping, setParameterMapping] = useState('{}');

  const reload = useCallback(async () => {
    setLoading(true);
    const [chainAnswer, definitionAnswer] = await Promise.all([
      listPipelineChains(props.definitionId, current, size),
      listPipelines(1, 200),
    ]);
    let good = true;
    if (isFailure(chainAnswer)) {
      onReadFailureRef.current(chainAnswer);
      good = false;
    } else {
      setPage(chainAnswer);
    }
    if (isFailure(definitionAnswer)) {
      onReadFailureRef.current(definitionAnswer);
      good = false;
    } else {
      setDefinitions(definitionAnswer.records);
    }
    if (good) onReadFailureRef.current(null);
    setLoading(false);
  }, [props.definitionId, current, size]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const open = (chain: PipelineChainView | 'new') => {
    setEditing(chain);
    setDownstreamDefinitionId(chain === 'new' ? undefined : chain.downstreamDefinitionId);
    setOnStatus(chain === 'new' ? 'SUCCEEDED' : chain.onStatus);
    setWhenExpression(chain === 'new' ? '' : (chain.whenExpression ?? ''));
    setOnBusy(chain === 'new' ? 'SKIP' : chain.onBusy);
    setQueueTtlSeconds(chain === 'new' ? 3600 : chain.queueTtlSeconds);
    setEnabled(chain === 'new' ? true : chain.enabled);
    setParameterMapping(chain === 'new' ? '{}' : JSON.stringify(chain.parameterMapping, null, 2));
  };

  const save = async () => {
    if (!editing || !downstreamDefinitionId) return;
    let mapping: Record<string, string>;
    try {
      const parsed: unknown = JSON.parse(parameterMapping);
      if (
        typeof parsed !== 'object' ||
        parsed === null ||
        Array.isArray(parsed) ||
        Object.values(parsed).some((value) => typeof value !== 'string')
      ) {
        throw new Error('mapping');
      }
      mapping = parsed as Record<string, string>;
    } catch {
      onWriteFailure({
        kind: 'unknown',
        code: 'PIPELINE_CHAIN_INVALID',
        message: { text: t('pipelines.chains.mappingInvalid') },
      });
      return;
    }
    const body: PipelineChainWrite = {
      downstreamDefinitionId,
      downstreamDefinitionVersion: editing === 'new' ? null : editing.downstreamDefinitionVersion,
      parameterMapping: mapping,
      onStatus,
      whenExpression: whenExpression.trim(),
      onBusy,
      queueTtlSeconds,
      enabled,
    };
    setBusy(true);
    const answer =
      editing === 'new'
        ? await createPipelineChain(props.definitionId, body)
        : await updatePipelineChain(editing.id, body);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    setEditing(null);
    await reload();
  };

  const remove = async (chain: PipelineChainView) => {
    setBusy(true);
    const answer = await deletePipelineChain(chain.id);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    await reload();
  };

  const toggle = async (chain: PipelineChainView) => {
    setBusy(true);
    const answer = await updatePipelineChain(chain.id, { enabled: !chain.enabled });
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    await reload();
  };

  const definitionName = (id: string) =>
    definitions.find((definition) => definition.id === id)?.name ?? id;

  const columns = [
    {
      title: t('pipelines.chains.downstream'),
      key: 'downstream',
      render: (_: unknown, chain: PipelineChainView) =>
        definitionName(chain.downstreamDefinitionId),
    },
    {
      title: t('pipelines.chains.onStatus'),
      dataIndex: 'onStatus',
      key: 'onStatus',
      render: (status: PipelineChainOnStatus) => <Tag>{status}</Tag>,
    },
    {
      title: t('pipelines.chains.onBusy'),
      dataIndex: 'onBusy',
      key: 'onBusy',
    },
    {
      title: t('pipelines.chains.ttl'),
      dataIndex: 'queueTtlSeconds',
      key: 'queueTtlSeconds',
    },
    {
      title: t('pipelines.enabled'),
      dataIndex: 'enabled',
      key: 'enabled',
      render: (_: unknown, chain: PipelineChainView) => (
        <Can action="MANAGE_PIPELINE_CHAINS">
          <Switch checked={chain.enabled} disabled={busy} onChange={() => void toggle(chain)} />
        </Can>
      ),
    },
    {
      title: t('common.actions'),
      key: 'actions',
      render: (_: unknown, chain: PipelineChainView) => (
        <Can action="MANAGE_PIPELINE_CHAINS">
          <Space>
            <Button icon={<EditOutlined />} onClick={() => open(chain)} />
            <Popconfirm title={`${t('pipelines.delete')}?`} onConfirm={() => void remove(chain)}>
              <Button danger icon={<DeleteOutlined />} />
            </Popconfirm>
          </Space>
        </Can>
      ),
    },
  ];

  return (
    <Card
      title={t('pipelines.chains.title')}
      extra={
        <Space>
          <Can action="MANAGE_PIPELINE_CHAINS">
            <Button
              type="primary"
              icon={<PlusOutlined />}
              aria-label={t('pipelines.chains.create')}
              onClick={() => open('new')}
            >
              {t('pipelines.chains.create')}
            </Button>
          </Can>
          <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void reload()} />
        </Space>
      }
    >
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <Typography.Text type="secondary">{t('pipelines.chains.description')}</Typography.Text>
        {page?.records?.length === 0 ? <Empty description={t('pipelines.chains.empty')} /> : null}
        <Table
          rowKey="id"
          loading={loading}
          dataSource={page?.records ?? []}
          columns={columns}
          pagination={false}
        />
        <Pagination
          current={current}
          pageSize={size}
          total={page?.total ?? 0}
          showSizeChanger
          onChange={(nextCurrent, nextSize) => {
            setCurrent(nextCurrent);
            setSize(nextSize);
          }}
        />
      </Space>
      <Modal
        title={editing === 'new' ? t('pipelines.chains.create') : t('pipelines.chains.edit')}
        open={editing != null}
        onOk={() => void save()}
        onCancel={() => setEditing(null)}
        confirmLoading={busy}
        okButtonProps={{ disabled: !downstreamDefinitionId }}
      >
        <Space orientation="vertical" size={12} style={{ width: '100%' }}>
          <label htmlFor="chain-downstream">
            {t('pipelines.chains.downstream')}
            <Select
              id="chain-downstream"
              style={{ width: '100%' }}
              value={downstreamDefinitionId}
              onChange={setDownstreamDefinitionId}
              options={definitions.map((definition) => ({
                value: definition.id,
                label: definition.name,
                disabled: definition.id === props.definitionId,
              }))}
            />
          </label>
          <label htmlFor="chain-status">
            {t('pipelines.chains.onStatus')}
            <Select
              id="chain-status"
              style={{ width: '100%' }}
              value={onStatus}
              onChange={setOnStatus}
              options={STATUSES.map((status) => ({ value: status, label: status }))}
            />
          </label>
          <label htmlFor="chain-when">
            {t('pipelines.chains.when')}
            <Input.TextArea
              id="chain-when"
              value={whenExpression}
              onChange={(event) => setWhenExpression(event.target.value)}
              placeholder="outputs.deploy == 'success'"
              autoSize={{ minRows: 2, maxRows: 4 }}
            />
          </label>
          <label htmlFor="chain-mapping">
            {t('pipelines.chains.mapping')}
            <Input.TextArea
              id="chain-mapping"
              value={parameterMapping}
              onChange={(event) => setParameterMapping(event.target.value)}
              autoSize={{ minRows: 3, maxRows: 6 }}
            />
          </label>
          <Space wrap>
            <label htmlFor="chain-busy">
              {t('pipelines.chains.onBusy')}
              <Select
                id="chain-busy"
                value={onBusy}
                onChange={setOnBusy}
                options={[
                  { value: 'SKIP', label: 'SKIP' },
                  { value: 'QUEUE', label: 'QUEUE' },
                ]}
              />
            </label>
            <label htmlFor="chain-ttl">
              {t('pipelines.chains.ttl')}
              <InputNumber
                id="chain-ttl"
                min={1}
                max={86400}
                value={queueTtlSeconds}
                onChange={(value) => setQueueTtlSeconds(value ?? 3600)}
              />
            </label>
            <span>{t('pipelines.enabled')}</span>
            <Switch checked={enabled} onChange={setEnabled} />
          </Space>
        </Space>
      </Modal>
    </Card>
  );
}
