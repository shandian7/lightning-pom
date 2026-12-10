import {
  DatabaseOutlined,
  InboxOutlined,
  PlusOutlined,
  QuestionCircleOutlined,
  SearchOutlined,
} from '@ant-design/icons';
import {
  App as AntApp,
  Button,
  Card,
  Drawer,
  Empty,
  Form,
  Input,
  InputNumber,
  Modal,
  Popconfirm,
  Select,
  Space,
  Table,
  Tag,
  Tooltip,
  Typography,
} from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState, type DragEvent } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  archiveKbDataset,
  createKbDataset,
  deleteKbDocument,
  ingestKbDocument,
  isFailure,
  listKbChunks,
  listKbDatasets,
  listKbDocuments,
  searchKb,
  updateKbDataset,
  type Failure,
  type KbChunkView,
  type KbDatasetView,
  type KbDocumentView,
  type KbSearchView,
  type Page,
} from '../../api/api';
import { FailureAlert, type Reporter } from '../../components/FailureAlert';
import { t } from '../../i18n/i18n';
import { usePermissions } from '../../permissions/PermissionProvider';
import { when } from '../../utils/time';

const MODES = ['VECTOR', 'FULLTEXT', 'HYBRID'] as const;
type Mode = (typeof MODES)[number];
const DEFAULT_DATASET_ID = '00000000-0000-0000-0000-000000000001';
const CHUNK_CHARS = 800;
const MAX_FILE_BYTES = 1024 * 1024;
const SAMPLE_KEYS = ['kb.bench.sample1', 'kb.bench.sample2', 'kb.bench.sample3'] as const;
type DatasetBody = {
  name: string;
  description?: string | null;
  topK?: number;
  scoreThreshold?: number;
};
type ImportValues = {
  datasetId: string;
  title: string;
  sourceType: string;
  sourceRef?: string;
  content?: string;
};
type MergedHit = {
  key: string;
  rank: number;
  content: string;
  title: string;
  heading: string | null;
  scores: Partial<Record<Mode, number>>;
  best: number;
};

/** The knowledge workspace: one dataset context, a document table, and drawers for import, bench and chunks. */
export function KnowledgeCard(props: { report: Reporter }) {
  const { message } = AntApp.useApp();
  const permissions = usePermissions();
  const canManage = permissions.can('MANAGE_KB');
  const onReadFailure = props.report('kb.documents');
  const onWriteFailure = props.report('kb.documents-write');

  const [datasets, setDatasets] = useState<KbDatasetView[]>([]);
  const [datasetsLoading, setDatasetsLoading] = useState(true);
  const [selected, setSelected] = useState('');
  const [page, setPage] = useState<Page<KbDocumentView> | null>(null);
  const [current, setCurrent] = useState(1);
  const [loading, setLoading] = useState(false);
  const [failure, setFailure] = useState<Failure | null>(null);

  const [datasetsOpen, setDatasetsOpen] = useState(false);
  const [datasetModal, setDatasetModal] = useState(false);
  const [editingDataset, setEditingDataset] = useState<KbDatasetView | null>(null);
  const [datasetBusy, setDatasetBusy] = useState(false);
  const [datasetForm] = Form.useForm<DatasetBody>();

  const [importOpen, setImportOpen] = useState(false);
  const [importForm] = Form.useForm<ImportValues>();
  const [importBusy, setImportBusy] = useState(false);
  const [file, setFile] = useState<{ name: string; size: number; text: string } | null>(null);
  const [fileError, setFileError] = useState<string | null>(null);
  const [reading, setReading] = useState(false);
  const [dragActive, setDragActive] = useState(false);
  const fileInputRef = useRef<HTMLInputElement>(null);
  const importContent = Form.useWatch('content', importForm) ?? '';
  const importText = file?.text ?? importContent;

  const [benchOpen, setBenchOpen] = useState(false);
  const [query, setQuery] = useState('');
  const [topK, setTopK] = useState(5);
  const [results, setResults] = useState<Partial<Record<Mode, KbSearchView | Failure>>>({});
  const [searching, setSearching] = useState(false);

  const [chunksFor, setChunksFor] = useState<KbDocumentView | null>(null);
  const [chunks, setChunks] = useState<KbChunkView[]>([]);
  const [chunksLoading, setChunksLoading] = useState(false);
  const [chunkQuery, setChunkQuery] = useState('');

  const [highlighted, setHighlighted] = useState<string | null>(null);
  const highlightTimer = useRef<number | null>(null);

  const activeDatasets = useMemo(
    () => datasets.filter((item) => item.status === 'ACTIVE'),
    [datasets],
  );
  const selectedDataset = useMemo(
    () => activeDatasets.find((item) => item.id === selected) ?? null,
    [activeDatasets, selected],
  );

  const loadDatasets = useCallback(async () => {
    setDatasetsLoading(true);
    const answer = await listKbDatasets();
    setDatasetsLoading(false);
    if (isFailure(answer)) {
      setFailure(answer);
      onReadFailure(answer);
      return;
    }
    setDatasets(answer);
    setSelected((value) => {
      if (value && answer.some((item) => item.id === value && item.status === 'ACTIVE')) {
        return value;
      }
      return answer.find((item) => item.status === 'ACTIVE')?.id ?? '';
    });
    onReadFailure(null);
  }, [onReadFailure]);

  const loadDocuments = useCallback(
    async (pageNumber: number, datasetId: string) => {
      if (!datasetId) {
        setPage(null);
        return;
      }
      setLoading(true);
      const answer = await listKbDocuments(pageNumber, DEFAULT_PAGE_SIZE, datasetId);
      setLoading(false);
      if (isFailure(answer)) {
        setFailure(answer);
        onReadFailure(answer);
        return;
      }
      setFailure(null);
      onReadFailure(null);
      setPage(answer);
      setCurrent(pageNumber);
    },
    [onReadFailure],
  );

  useEffect(() => {
    void loadDatasets();
  }, [loadDatasets]);

  useEffect(() => {
    void loadDocuments(1, selected);
    setResults({});
  }, [loadDocuments, selected]);

  useEffect(
    () => () => {
      if (highlightTimer.current !== null) {
        window.clearTimeout(highlightTimer.current);
      }
    },
    [],
  );

  const flashRow = useCallback((id: string) => {
    setHighlighted(id);
    if (highlightTimer.current !== null) {
      window.clearTimeout(highlightTimer.current);
    }
    highlightTimer.current = window.setTimeout(() => setHighlighted(null), 4000);
  }, []);

  const openDatasetModal = useCallback(
    (dataset?: KbDatasetView) => {
      setEditingDataset(dataset ?? null);
      datasetForm.resetFields();
      datasetForm.setFieldsValue(
        dataset
          ? {
              name: dataset.name,
              description: dataset.description,
              topK: dataset.topK,
              scoreThreshold: dataset.scoreThreshold,
            }
          : { topK: 5, scoreThreshold: 0.3 },
      );
      setDatasetModal(true);
    },
    [datasetForm],
  );

  const saveDataset = useCallback(
    async (body: DatasetBody) => {
      setDatasetBusy(true);
      const answer = editingDataset
        ? await updateKbDataset(editingDataset.id, body)
        : await createKbDataset(body);
      setDatasetBusy(false);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      setDatasetModal(false);
      setEditingDataset(null);
      message.success(t('kb.dataset.created'));
      await loadDatasets();
      if (!editingDataset) {
        setSelected(answer.id);
        importForm.setFieldsValue({ datasetId: answer.id, sourceType: 'SOP' });
        setFile(null);
        setFileError(null);
        setImportOpen(true);
      }
    },
    [editingDataset, importForm, loadDatasets, message, onWriteFailure],
  );

  const archiveDataset = useCallback(
    async (dataset: KbDatasetView) => {
      const answer = await archiveKbDataset(dataset.id);
      if (answer !== true) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      await loadDatasets();
    },
    [loadDatasets, onWriteFailure],
  );

  const openImport = useCallback(() => {
    importForm.resetFields();
    importForm.setFieldsValue({ datasetId: selected, sourceType: 'SOP' });
    setFile(null);
    setFileError(null);
    setImportOpen(true);
  }, [importForm, selected]);

  const readFile = useCallback(
    async (picked: File) => {
      setFileError(null);
      if (picked.size > MAX_FILE_BYTES) {
        setFile(null);
        setFileError(t('kb.ingest.fileTooLarge'));
        return;
      }
      if (!/\.(txt|md)$/i.test(picked.name)) {
        setFile(null);
        setFileError(t('kb.import.support'));
        return;
      }
      setReading(true);
      try {
        const text = await picked.text();
        setFile({ name: picked.name, size: picked.size, text });
        importForm.setFieldsValue({
          title: picked.name.replace(/\.(txt|md)$/i, ''),
          sourceRef: picked.name,
        });
      } catch {
        setFile(null);
        setFileError(t('kb.import.support'));
      } finally {
        setReading(false);
      }
    },
    [importForm],
  );

  const onDrop = useCallback(
    (event: DragEvent<HTMLButtonElement>) => {
      event.preventDefault();
      setDragActive(false);
      const picked = event.dataTransfer.files?.[0];
      if (picked) {
        void readFile(picked);
      }
    },
    [readFile],
  );

  const ingest = useCallback(
    async (values: ImportValues) => {
      const content = file?.text ?? values.content ?? '';
      if (content.trim().length === 0) {
        importForm.setFields([{ name: 'content', errors: [t('kb.column.content')] }]);
        return;
      }
      setImportBusy(true);
      const answer = await ingestKbDocument({
        datasetId: values.datasetId,
        title: values.title.trim(),
        sourceType: values.sourceType,
        sourceRef: values.sourceRef?.trim() || file?.name || '',
        content,
      });
      setImportBusy(false);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      message.success(t('kb.import.success', { count: answer.chunkCount }));
      setImportOpen(false);
      setSelected(values.datasetId);
      setFile(null);
      importForm.resetFields();
      await loadDocuments(1, values.datasetId);
      flashRow(answer.id);
    },
    [file, flashRow, importForm, loadDocuments, message, onWriteFailure],
  );

  const removeDocument = useCallback(
    async (id: string) => {
      const answer = await deleteKbDocument(id);
      if (answer !== true) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      await loadDocuments(current, selected);
    },
    [current, loadDocuments, onWriteFailure, selected],
  );

  const openChunks = useCallback(
    async (document: KbDocumentView) => {
      setChunksFor(document);
      setChunkQuery('');
      setChunksLoading(true);
      const answer = await listKbChunks(document.id);
      setChunksLoading(false);
      if (isFailure(answer)) {
        setChunks([]);
        onReadFailure(answer);
        return;
      }
      setChunks(answer);
    },
    [onReadFailure],
  );

  const runBench = useCallback(
    async (sample?: string) => {
      const text = (sample ?? query).trim();
      if (text.length === 0) {
        return;
      }
      setQuery(text);
      setSearching(true);
      const answers = await Promise.all(
        MODES.map((mode) => searchKb(text, mode, topK, selected || null)),
      );
      setSearching(false);
      setResults(
        Object.fromEntries(MODES.map((mode, index) => [mode, answers[index]])) as Partial<
          Record<Mode, KbSearchView | Failure>
        >,
      );
    },
    [query, selected, topK],
  );

  const mergedHits = useMemo<MergedHit[]>(() => {
    const merged = new Map<string, MergedHit>();
    for (const mode of MODES) {
      const result = results[mode];
      if (result === undefined || isFailure(result)) {
        continue;
      }
      for (const hit of result.hits) {
        const key = `${hit.documentId}-${hit.ordinal}`;
        const row = merged.get(key) ?? {
          key,
          rank: 0,
          content: hit.content,
          title: hit.title,
          heading: hit.heading,
          scores: {},
          best: 0,
        };
        row.scores[mode] = hit.score;
        row.best = Math.max(row.best, hit.score);
        merged.set(key, row);
      }
    }
    return [...merged.values()]
      .sort((left, right) => right.best - left.best)
      .map((row, index) => ({ ...row, rank: index + 1 }));
  }, [results]);

  const filteredChunks = useMemo(() => {
    const needle = chunkQuery.trim().toLowerCase();
    if (needle.length === 0) {
      return chunks;
    }
    return chunks.filter(
      (chunk) =>
        (chunk.heading ?? '').toLowerCase().includes(needle) ||
        chunk.content.toLowerCase().includes(needle),
    );
  }, [chunkQuery, chunks]);

  const estimatedChunks = useMemo(
    () =>
      importText.trim().length === 0 ? 0 : Math.max(1, Math.ceil(importText.length / CHUNK_CHARS)),
    [importText],
  );

  const documentColumns: TableProps<KbDocumentView>['columns'] = useMemo(
    () => [
      { title: t('kb.column.title'), dataIndex: 'title', ellipsis: true },
      { title: t('kb.column.source'), dataIndex: 'sourceType', width: 100 },
      {
        title: t('kb.column.chunks'),
        dataIndex: 'chunkCount',
        width: 110,
        render: (count: number, row: KbDocumentView) => (
          <Button size="small" type="link" onClick={() => void openChunks(row)}>
            {count}
          </Button>
        ),
      },
      {
        title: t('kb.column.createdAt'),
        dataIndex: 'createdAt',
        width: 170,
        render: (at: string) => when(at),
      },
      {
        title: t('common.actions'),
        key: 'actions',
        width: 90,
        render: (_: unknown, row: KbDocumentView) =>
          canManage ? (
            <Popconfirm
              title={t('kb.delete.confirm')}
              description={t('kb.delete.description')}
              okButtonProps={{ danger: true }}
              onConfirm={() => void removeDocument(row.id)}
            >
              <Button size="small" danger>
                {t('common.delete')}
              </Button>
            </Popconfirm>
          ) : null,
      },
    ],
    [canManage, openChunks, removeDocument],
  );

  const datasetColumns: TableProps<KbDatasetView>['columns'] = useMemo(
    () => [
      { title: t('kb.dataset.name'), dataIndex: 'name', ellipsis: true },
      {
        title: t('kb.dataset.status'),
        dataIndex: 'status',
        width: 100,
        render: (status: string) => (
          <Tag>{t(`kb.dataset.status.${status}` as 'kb.dataset.status.ACTIVE')}</Tag>
        ),
      },
      { title: t('kb.dataset.topK'), dataIndex: 'topK', width: 80 },
      {
        title: t('kb.dataset.threshold'),
        dataIndex: 'scoreThreshold',
        width: 100,
        render: (value: number) => value.toFixed(2),
      },
      {
        title: t('kb.dataset.updatedAt'),
        dataIndex: 'updatedAt',
        width: 170,
        render: (at: string) => when(at),
      },
      {
        title: t('common.actions'),
        key: 'actions',
        width: 160,
        render: (_: unknown, row: KbDatasetView) => (
          <Space size={4}>
            <Button size="small" onClick={() => openDatasetModal(row)}>
              {t('kb.dataset.edit')}
            </Button>
            <Popconfirm
              title={t('kb.dataset.archive')}
              onConfirm={() => void archiveDataset(row)}
              disabled={row.id === DEFAULT_DATASET_ID || row.status !== 'ACTIVE'}
            >
              <Button
                size="small"
                danger
                disabled={row.id === DEFAULT_DATASET_ID || row.status !== 'ACTIVE'}
              >
                {t('kb.dataset.archive')}
              </Button>
            </Popconfirm>
          </Space>
        ),
      },
    ],
    [archiveDataset, openDatasetModal],
  );

  const benchColumns: TableProps<MergedHit>['columns'] = useMemo(() => {
    const latency = (mode: Mode) => {
      const result = results[mode];
      if (result === undefined) {
        return null;
      }
      return isFailure(result) ? (
        <Tag color="red">{result.code ?? t('kb.bench.failed')}</Tag>
      ) : (
        <Tag>{`${result.tookMillis} ms`}</Tag>
      );
    };
    return [
      { title: t('kb.bench.rank'), dataIndex: 'rank', width: 56 },
      {
        title: t('kb.bench.content'),
        dataIndex: 'content',
        ellipsis: true,
        render: (content: string) => (
          <Tooltip title={content}>
            <span>{content}</span>
          </Tooltip>
        ),
      },
      {
        title: t('kb.bench.source'),
        key: 'source',
        width: 200,
        ellipsis: true,
        render: (_: unknown, row: MergedHit) =>
          row.heading ? `${row.title} · ${row.heading}` : row.title,
      },
      ...MODES.map((mode) => ({
        title: (
          <Space size={4}>
            {mode}
            {latency(mode)}
          </Space>
        ),
        key: mode,
        width: 140,
        render: (_: unknown, row: MergedHit) => {
          const score = row.scores[mode];
          if (score === undefined) {
            return <Typography.Text type="secondary">—</Typography.Text>;
          }
          return (
            <Typography.Text
              strong={score === row.best}
              type={score === row.best ? 'success' : undefined}
            >
              {score.toFixed(3)}
            </Typography.Text>
          );
        },
      })),
    ];
  }, [results]);

  if (!datasetsLoading && activeDatasets.length === 0) {
    return (
      <Card size="small">
        <Empty description={t('kb.dataset.empty.body')}>
          {canManage ? (
            <Button type="primary" icon={<PlusOutlined />} onClick={() => openDatasetModal()}>
              {t('kb.dataset.empty.cta')}
            </Button>
          ) : null}
        </Empty>
        <DatasetModal
          open={datasetModal}
          editing={editingDataset}
          form={datasetForm}
          busy={datasetBusy}
          onCancel={() => setDatasetModal(false)}
          onFinish={(values) => void saveDataset(values)}
        />
      </Card>
    );
  }

  return (
    <Space orientation="vertical" size={12} style={{ width: '100%' }}>
      {failure ? (
        <FailureAlert
          failure={failure}
          onClose={() => setFailure(null)}
          onRetry={() => void loadDocuments(current, selected)}
          closable={false}
        />
      ) : null}

      <div
        style={{
          position: 'sticky',
          top: 0,
          zIndex: 2,
          background: 'var(--lp-bg)',
          paddingBlock: 'var(--lp-space-2)',
          display: 'flex',
          flexWrap: 'wrap',
          gap: 'var(--lp-space-2)',
          alignItems: 'center',
        }}
      >
        <Typography.Text type="secondary">{t('kb.context.dataset')}</Typography.Text>
        <Select
          aria-label={t('kb.context.dataset')}
          style={{ minWidth: 260 }}
          loading={datasetsLoading}
          value={selected || undefined}
          onChange={setSelected}
          options={activeDatasets.map((dataset) => ({ value: dataset.id, label: dataset.name }))}
        />
        {selectedDataset ? (
          <>
            <Tag>{t('kb.context.docs', { count: page?.total ?? 0 })}</Tag>
            <Typography.Text type="secondary">
              {`TopK ${selectedDataset.topK} · ${selectedDataset.scoreThreshold.toFixed(2)}`}
            </Typography.Text>
          </>
        ) : null}
        {canManage ? (
          <Button icon={<DatabaseOutlined />} onClick={() => setDatasetsOpen(true)}>
            {t('kb.context.manage')}
          </Button>
        ) : null}
        {canManage ? (
          <Button type="primary" icon={<PlusOutlined />} onClick={openImport}>
            {t('kb.context.import')}
          </Button>
        ) : null}
        <Button icon={<SearchOutlined />} onClick={() => setBenchOpen(true)}>
          {t('kb.context.bench')}
        </Button>
      </div>

      <Card size="small" title={t('kb.documents.title')}>
        <Table
          rowKey="id"
          size="small"
          loading={loading}
          dataSource={page?.records ?? []}
          columns={documentColumns}
          rowClassName={(row) => (row.id === highlighted ? 'lp-kb-row-flash' : '')}
          pagination={{
            current,
            pageSize: DEFAULT_PAGE_SIZE,
            total: page?.total ?? 0,
            onChange: (next) => void loadDocuments(next, selected),
          }}
          scroll={{ x: 760 }}
          locale={{ emptyText: <Empty description={t('kb.documents.empty')} /> }}
        />
      </Card>

      <Drawer
        open={importOpen}
        title={t('kb.import.title')}
        width={560}
        onClose={() => setImportOpen(false)}
        destroyOnHidden
      >
        <Form form={importForm} layout="vertical" onFinish={(values) => void ingest(values)}>
          <Form.Item name="datasetId" label={t('kb.import.dataset')} rules={[{ required: true }]}>
            <Select
              options={activeDatasets.map((dataset) => ({
                value: dataset.id,
                label: dataset.name,
              }))}
            />
          </Form.Item>
          <Form.Item label={t('kb.import.selected')}>
            <button
              type="button"
              className="lp-kb-dropzone"
              style={{
                border: `1px dashed ${dragActive ? 'var(--lp-accent)' : 'var(--lp-border)'}`,
                borderRadius: 8,
                padding: 20,
                textAlign: 'center',
                cursor: 'pointer',
                background: dragActive ? 'var(--lp-accent-soft)' : undefined,
                font: 'inherit',
                color: 'inherit',
                width: '100%',
              }}
              onClick={() => fileInputRef.current?.click()}
              onKeyDown={(event) => {
                if (event.key === 'Enter' || event.key === ' ') {
                  event.preventDefault();
                  fileInputRef.current?.click();
                }
              }}
              onDragOver={(event) => {
                event.preventDefault();
                setDragActive(true);
              }}
              onDragLeave={() => setDragActive(false)}
              onDrop={onDrop}
            >
              <InboxOutlined style={{ fontSize: 28, color: 'var(--lp-accent)' }} />
              <div>{t('kb.import.dropzone')}</div>
              <Typography.Text type="secondary">{t('kb.import.support')}</Typography.Text>
            </button>
            <input
              ref={fileInputRef}
              type="file"
              accept=".txt,.md,text/plain,text/markdown"
              hidden
              onChange={(event) => {
                const picked = event.target.files?.[0];
                if (picked) {
                  void readFile(picked);
                }
                event.target.value = '';
              }}
            />
            {reading ? (
              <Typography.Text type="secondary">{t('kb.import.reading')}</Typography.Text>
            ) : null}
            {file ? (
              <Space style={{ marginTop: 8 }}>
                <Tag>{`${file.name} · ${(file.size / 1024).toFixed(1)} KiB`}</Tag>
                <Button
                  size="small"
                  onClick={() => {
                    setFile(null);
                    importForm.setFieldsValue({ title: '', sourceRef: '' });
                  }}
                >
                  {t('kb.import.remove')}
                </Button>
              </Space>
            ) : null}
            {fileError ? (
              <Typography.Text type="danger">
                {fileError}{' '}
                <Button size="small" type="link" onClick={() => fileInputRef.current?.click()}>
                  {t('failure.retry')}
                </Button>
              </Typography.Text>
            ) : null}
          </Form.Item>
          <Form.Item name="title" label={t('kb.column.title')} rules={[{ required: true }]}>
            <Input maxLength={200} />
          </Form.Item>
          <Form.Item
            name="sourceType"
            label={
              <Space size={4}>
                {t('kb.column.source')}
                <Tooltip title={t('kb.field.sourceHint')}>
                  <QuestionCircleOutlined />
                </Tooltip>
              </Space>
            }
          >
            <Select
              options={['SOP', 'MANUAL', 'TICKET'].map((value) => ({ value, label: value }))}
            />
          </Form.Item>
          <Form.Item
            name="sourceRef"
            label={
              <Space size={4}>
                {t('kb.column.sourceRef')}
                <Tooltip title={t('kb.field.sourceRefHint')}>
                  <QuestionCircleOutlined />
                </Tooltip>
              </Space>
            }
          >
            <Input maxLength={200} />
          </Form.Item>
          <Form.Item name="content" label={t('kb.column.content')}>
            <Input.TextArea
              rows={8}
              placeholder={t('kb.ingest.placeholder')}
              onChange={() => setFile(null)}
              disabled={file !== null}
            />
          </Form.Item>
          <Space>
            <Typography.Text type="secondary">
              {t('kb.import.charCount', { count: importText.length })}
            </Typography.Text>
            <Typography.Text type="secondary">
              {t('kb.import.chunkEstimate', { count: estimatedChunks })}
            </Typography.Text>
          </Space>
          <div style={{ marginTop: 12 }}>
            <Button
              type="primary"
              htmlType="submit"
              loading={importBusy}
              disabled={!selectedDataset}
            >
              {t('kb.action.ingest')}
            </Button>
          </div>
        </Form>
      </Drawer>

      <Drawer
        open={benchOpen}
        title={t('kb.context.bench')}
        width={980}
        onClose={() => setBenchOpen(false)}
        destroyOnHidden
      >
        <Space orientation="vertical" size={12} style={{ width: '100%' }}>
          {selectedDataset ? (
            <Typography.Text type="secondary">
              {`${t('kb.bench.scope')}: ${selectedDataset.name}`}
            </Typography.Text>
          ) : null}
          <Space wrap>
            <Input
              aria-label={t('kb.bench.query')}
              value={query}
              onChange={(event) => setQuery(event.target.value)}
              placeholder={t('kb.bench.query')}
              style={{ width: 360 }}
              onPressEnter={() => void runBench()}
            />
            <Tooltip title="1-50">
              <InputNumber
                min={1}
                max={50}
                value={topK}
                onChange={(value) => setTopK(value ?? 5)}
                addonBefore="topK"
                aria-label={t('kb.bench.topK')}
              />
            </Tooltip>
            <Button type="primary" loading={searching} onClick={() => void runBench()}>
              {t('kb.bench.run')}
            </Button>
          </Space>
          {Object.keys(results).length === 0 ? (
            <Card size="small" title={t('kb.bench.samples')}>
              {page?.total === 0 ? (
                <Empty description={t('kb.bench.noDocs')}>
                  {canManage ? (
                    <Button type="primary" onClick={openImport}>
                      {t('kb.context.import')}
                    </Button>
                  ) : null}
                </Empty>
              ) : (
                <Space orientation="vertical" size={4}>
                  {SAMPLE_KEYS.map((key) => (
                    <Button key={key} type="link" onClick={() => void runBench(t(key))}>
                      {t(key)}
                    </Button>
                  ))}
                </Space>
              )}
            </Card>
          ) : (
            <Table
              rowKey="key"
              size="small"
              loading={searching}
              dataSource={mergedHits}
              columns={benchColumns}
              pagination={false}
              scroll={{ x: 900 }}
              locale={{ emptyText: <Empty description={t('kb.bench.empty')} /> }}
            />
          )}
        </Space>
      </Drawer>

      <Drawer
        open={chunksFor !== null}
        title={chunksFor ? `${t('kb.chunks.title')}: ${chunksFor.title}` : t('kb.chunks.title')}
        width={720}
        onClose={() => setChunksFor(null)}
        destroyOnHidden
      >
        <Space orientation="vertical" size={8} style={{ width: '100%' }}>
          <Input
            allowClear
            prefix={<SearchOutlined />}
            placeholder={t('kb.chunks.search')}
            value={chunkQuery}
            onChange={(event) => setChunkQuery(event.target.value)}
          />
          <Table
            rowKey="id"
            size="small"
            loading={chunksLoading}
            dataSource={filteredChunks}
            pagination={false}
            columns={[
              { title: '#', dataIndex: 'ordinal', width: 50 },
              { title: t('kb.column.title'), dataIndex: 'heading', width: 180, ellipsis: true },
              { title: t('kb.column.content'), dataIndex: 'content', ellipsis: true },
              { title: 'tokens', dataIndex: 'tokenCount', width: 80 },
            ]}
            locale={{ emptyText: <Empty description={t('kb.chunks.empty')} /> }}
          />
        </Space>
      </Drawer>

      <Drawer
        open={datasetsOpen}
        title={t('kb.context.manage')}
        width={720}
        onClose={() => setDatasetsOpen(false)}
        extra={
          <Button icon={<PlusOutlined />} onClick={() => openDatasetModal()}>
            {t('kb.dataset.create')}
          </Button>
        }
      >
        <Table
          rowKey="id"
          size="small"
          loading={datasetsLoading}
          dataSource={datasets}
          columns={datasetColumns}
          pagination={false}
        />
      </Drawer>

      <DatasetModal
        open={datasetModal}
        editing={editingDataset}
        form={datasetForm}
        busy={datasetBusy}
        onCancel={() => setDatasetModal(false)}
        onFinish={(values) => void saveDataset(values)}
      />
    </Space>
  );
}

function DatasetModal(props: {
  open: boolean;
  editing: KbDatasetView | null;
  form: ReturnType<typeof Form.useForm<DatasetBody>>[0];
  busy: boolean;
  onCancel: () => void;
  onFinish: (values: DatasetBody) => void;
}) {
  return (
    <Modal
      open={props.open}
      title={props.editing ? t('kb.dataset.edit') : t('kb.dataset.create')}
      onCancel={props.onCancel}
      footer={null}
      destroyOnHidden
    >
      <Form
        form={props.form}
        layout="vertical"
        onFinish={props.onFinish}
        initialValues={{ topK: 5, scoreThreshold: 0.3 }}
      >
        <Form.Item name="name" label={t('kb.dataset.name')} rules={[{ required: true }]}>
          <Input maxLength={200} />
        </Form.Item>
        <Form.Item name="description" label={t('kb.dataset.description')}>
          <Input.TextArea rows={2} maxLength={500} />
        </Form.Item>
        <Form.Item name="topK" label={t('kb.dataset.topK')}>
          <InputNumber min={1} max={50} />
        </Form.Item>
        <Form.Item name="scoreThreshold" label={t('kb.dataset.threshold')}>
          <InputNumber min={0} max={1} step={0.05} />
        </Form.Item>
        <Button type="primary" htmlType="submit" loading={props.busy}>
          {t('kb.action.save')}
        </Button>
      </Form>
    </Modal>
  );
}
