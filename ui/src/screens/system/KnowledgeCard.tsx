import {
  Button,
  Card,
  Form,
  Input,
  InputNumber,
  Popconfirm,
  Select,
  Space,
  Table,
  Tag,
  Typography,
} from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  deleteKbDocument,
  ingestKbDocument,
  isFailure,
  listKbDocuments,
  searchKb,
  type Failure,
  type KbDocumentView,
  type KbSearchView,
  type Page,
} from '../../api/api';
import { FailureAlert, type Reporter } from '../../components/FailureAlert';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';

const MODES = ['VECTOR', 'FULLTEXT', 'HYBRID'] as const;
type Mode = (typeof MODES)[number];

/** Ingestion plus the retrieval bench: the same query runs through vector, full text and hybrid, side by side. */
export function KnowledgeCard(props: { report: Reporter }) {
  const onReadFailure = props.report('kb.documents');
  const onWriteFailure = props.report('kb.documents-write');
  const [page, setPage] = useState<Page<KbDocumentView> | null>(null);
  const [failure, setFailure] = useState<Failure | null>(null);
  const [busy, setBusy] = useState(false);
  const [form] = Form.useForm<{
    title: string;
    sourceType: string;
    sourceRef: string;
    content: string;
  }>();
  const [query, setQuery] = useState('');
  const [topK, setTopK] = useState(5);
  const [results, setResults] = useState<Partial<Record<Mode, KbSearchView | Failure>>>({});
  const [searching, setSearching] = useState(false);

  const reload = useCallback(async () => {
    const answer = await listKbDocuments(1, DEFAULT_PAGE_SIZE);
    if (isFailure(answer)) {
      setFailure(answer);
      onReadFailure(answer);
      return;
    }
    setFailure(null);
    onReadFailure(null);
    setPage(answer);
  }, [onReadFailure]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const ingest = useCallback(
    async (values: { title: string; sourceType: string; sourceRef: string; content: string }) => {
      setBusy(true);
      const answer = await ingestKbDocument({
        title: values.title.trim(),
        sourceType: values.sourceType,
        sourceRef: values.sourceRef?.trim() ?? '',
        content: values.content,
      });
      setBusy(false);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      form.resetFields();
      void reload();
    },
    [form, onWriteFailure, reload],
  );

  const remove = useCallback(
    async (id: string) => {
      const answer = await deleteKbDocument(id);
      if (answer !== true) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      void reload();
    },
    [onWriteFailure, reload],
  );

  const compare = useCallback(async () => {
    if (query.trim().length === 0) {
      return;
    }
    setSearching(true);
    const answers = await Promise.all(MODES.map((mode) => searchKb(query.trim(), mode, topK)));
    setSearching(false);
    setResults(
      Object.fromEntries(MODES.map((mode, index) => [mode, answers[index]])) as Partial<
        Record<Mode, KbSearchView | Failure>
      >,
    );
  }, [query, topK]);

  const columns: TableProps<KbDocumentView>['columns'] = useMemo(
    () => [
      { title: t('kb.column.title'), dataIndex: 'title', ellipsis: true },
      { title: t('kb.column.source'), dataIndex: 'sourceType', width: 110 },
      { title: t('kb.column.chunks'), dataIndex: 'chunkCount', width: 90 },
      {
        title: t('kb.column.createdAt'),
        dataIndex: 'createdAt',
        width: 180,
        render: (at: string) => when(at),
      },
      {
        title: t('system.column.actions'),
        key: 'actions',
        width: 90,
        render: (_: unknown, row: KbDocumentView) => (
          <Popconfirm title={t('kb.delete.confirm')} onConfirm={() => void remove(row.id)}>
            <Button size="small" danger>
              {t('common.delete')}
            </Button>
          </Popconfirm>
        ),
      },
    ],
    [t, when, remove],
  );

  return (
    <Space orientation="vertical" size={12} style={{ width: '100%' }}>
      {failure ? (
        <FailureAlert
          failure={failure}
          onClose={() => setFailure(null)}
          onRetry={() => void reload()}
          closable={false}
        />
      ) : null}
      <Card size="small" title={t('kb.ingest.title')}>
        <Form form={form} layout="vertical" onFinish={ingest} initialValues={{ sourceType: 'SOP' }}>
          <Space align="start" wrap>
            <Form.Item name="title" label={t('kb.column.title')} rules={[{ required: true }]}>
              <Input maxLength={200} style={{ width: 220 }} />
            </Form.Item>
            <Form.Item name="sourceType" label={t('kb.column.source')}>
              <Select
                style={{ width: 130 }}
                options={['SOP', 'MANUAL', 'TICKET'].map((value) => ({ value, label: value }))}
              />
            </Form.Item>
            <Form.Item name="sourceRef" label={t('kb.column.sourceRef')}>
              <Input maxLength={200} style={{ width: 220 }} />
            </Form.Item>
          </Space>
          <Form.Item name="content" label={t('kb.column.content')} rules={[{ required: true }]}>
            <Input.TextArea rows={5} placeholder={t('kb.ingest.placeholder')} />
          </Form.Item>
          <Button type="primary" htmlType="submit" loading={busy}>
            {t('kb.action.ingest')}
          </Button>
        </Form>
      </Card>

      <Card size="small" title={t('kb.documents.title')}>
        <Table
          rowKey="id"
          size="small"
          dataSource={page?.records ?? []}
          columns={columns}
          pagination={false}
          scroll={{ x: 760 }}
        />
      </Card>

      <Card size="small" title={t('kb.bench.title')}>
        <Space wrap>
          <Input
            aria-label={t('kb.bench.query')}
            value={query}
            onChange={(event) => setQuery(event.target.value)}
            placeholder={t('kb.bench.query')}
            style={{ width: 320 }}
            onPressEnter={() => void compare()}
          />
          <InputNumber
            min={1}
            max={50}
            value={topK}
            onChange={(value) => setTopK(value ?? 5)}
            addonBefore="topK"
            aria-label={t('kb.bench.topK')}
          />
          <Button type="primary" loading={searching} onClick={() => void compare()}>
            {t('kb.bench.run')}
          </Button>
        </Space>
        <Space
          align="start"
          size={12}
          style={{ width: '100%', marginTop: 'var(--lp-space-3)' }}
          wrap
        >
          {MODES.map((mode) => {
            const result = results[mode];
            return (
              <Card key={mode} size="small" title={mode} style={{ width: 360 }}>
                {result === undefined ? (
                  <Typography.Text type="secondary">{t('kb.bench.idle')}</Typography.Text>
                ) : isFailure(result) ? (
                  <Typography.Text type="danger">
                    {result.code ?? t('kb.bench.failed')}
                  </Typography.Text>
                ) : (
                  <>
                    <Space>
                      <Tag color="blue">{result.tookMillis} ms</Tag>
                      <Typography.Text type="secondary">{result.hitCount} hits</Typography.Text>
                    </Space>
                    <Table
                      rowKey="rank"
                      size="small"
                      pagination={false}
                      dataSource={result.hits}
                      columns={[
                        { title: '#', dataIndex: 'rank', width: 40 },
                        { title: t('kb.column.title'), dataIndex: 'title', ellipsis: true },
                        {
                          title: t('kb.column.score'),
                          dataIndex: 'score',
                          width: 90,
                          render: (value: number) => value.toFixed(3),
                        },
                      ]}
                    />
                  </>
                )}
              </Card>
            );
          })}
        </Space>
      </Card>
    </Space>
  );
}
