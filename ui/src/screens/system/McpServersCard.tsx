import {
  DeleteOutlined,
  EditOutlined,
  PlusOutlined,
  ReloadOutlined,
  SearchOutlined,
  ToolOutlined,
} from '@ant-design/icons';
import {
  Alert,
  Button,
  Drawer,
  Flex,
  Form,
  Input,
  InputNumber,
  Popconfirm,
  Progress,
  Select,
  Space,
  Switch,
  Tag,
  Typography,
} from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  createMcpServer,
  deleteMcpServer,
  isFailure,
  listMcpServers,
  syncMcpServerTools,
  testMcpServer,
  updateMcpServer,
  type Failure,
  type McpConnectionCategory,
  type McpConnectionTestView,
  type McpServerBody,
  type McpServerView,
  type McpToolSyncResult,
} from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { PageBar } from '../../components/PageBar';
import { ReadableTable } from '../../components/ReadableTable';
import { usePagedRead } from '../../hooks/usePagedRead';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';
import type { MessageKey } from '../../i18n/i18n';
import { McpServerToolsDrawer } from './McpServerToolsDrawer';
import './mcpServers.css';
import { useReadFailure } from '../../hooks/useReadFailure';

type EditorValues = {
  mcpServer: {
    name: string;
    description?: string;
    url: string;
    headers?: string;
    enabled: boolean;
    requestTimeoutMillis: number;
  };
};

type TestNotice = {
  ok: boolean;
  category: McpConnectionCategory;
  toolCount: number | null;
};

const TEST_CATEGORY_KEYS: Record<McpConnectionCategory, MessageKey> = {
  OK: 'mcp.servers.testCategory.OK',
  AUTH: 'mcp.servers.testCategory.AUTH',
  TIMEOUT: 'mcp.servers.testCategory.TIMEOUT',
  UNREACHABLE: 'mcp.servers.testCategory.UNREACHABLE',
  PROTOCOL: 'mcp.servers.testCategory.PROTOCOL',
  URL_BLOCKED: 'mcp.servers.testCategory.URL_BLOCKED',
  REDIRECT_BLOCKED: 'mcp.servers.testCategory.REDIRECT_BLOCKED',
  RESPONSE_TOO_LARGE: 'mcp.servers.testCategory.RESPONSE_TOO_LARGE',
};

function emptyEditor(): EditorValues {
  return {
    mcpServer: {
      name: '',
      description: '',
      url: '',
      // Never initialise this from the row: the management API deliberately has no header values.
      headers: '',
      enabled: true,
      requestTimeoutMillis: 30_000,
    },
  };
}

function editorValues(server: McpServerView): EditorValues {
  return {
    mcpServer: {
      name: server.name,
      description: server.description ?? '',
      url: server.url,
      headers: '',
      enabled: server.enabled,
      requestTimeoutMillis: server.requestTimeoutMillis,
    },
  };
}

function bodyOf(values: EditorValues['mcpServer']): McpServerBody | Failure {
  const rawHeaders = values.headers?.trim() ?? '';
  let headers: Record<string, string> | null | undefined;
  if (rawHeaders === '') {
    // Omitted on the wire: update preserves the stored encrypted headers.
    headers = undefined;
  } else {
    let parsed: unknown;
    try {
      parsed = JSON.parse(rawHeaders);
    } catch {
      return {
        kind: 'unknown',
        code: null,
        message: { key: 'mcp.servers.headers.invalidJson' },
      };
    }
    if (parsed === null) {
      // null is the explicit "preserve stored headers" spelling; a blank editor omits the field instead.
      headers = null;
    } else if (
      typeof parsed !== 'object' ||
      Array.isArray(parsed) ||
      Object.entries(parsed).some(([key, value]) => key.trim() === '' || typeof value !== 'string')
    ) {
      return {
        kind: 'unknown',
        code: null,
        message: { key: 'mcp.servers.headers.invalidObject' },
      };
    } else {
      headers = parsed as Record<string, string>;
    }
  }
  return {
    name: values.name.trim(),
    description: values.description?.trim() || null,
    url: values.url.trim(),
    ...(headers === undefined ? {} : { headers }),
    enabled: values.enabled,
    requestTimeoutMillis: values.requestTimeoutMillis,
  };
}

function withEnabled(server: McpServerView, enabled: boolean): McpServerBody {
  return {
    name: server.name,
    description: server.description,
    url: server.url,
    // Full mutable update; omission preserves headers and never echoes a secret.
    enabled,
    requestTimeoutMillis: server.requestTimeoutMillis,
  };
}

function hostOf(url: string): string {
  try {
    return new URL(url).host;
  } catch {
    return url;
  }
}

function syncSummary(result: McpToolSyncResult): string {
  const added = result.added ?? result.addedCount ?? result.newCount;
  const changed = result.changed ?? result.changedCount ?? result.definitionChangedCount;
  const pending = result.pendingCount ?? result.pendingReviewCount;
  const missing = result.missing ?? result.missingCount;
  const total = result.total ?? result.totalCount ?? result.toolCount;
  if (
    [added, changed, pending, missing, total].every(
      (value) => value === undefined || value === null,
    )
  ) {
    return t('mcp.servers.syncOk');
  }
  const shown = (value: number | null | undefined) =>
    value === null || value === undefined ? '—' : value;
  return t('mcp.servers.syncSummary', {
    added: shown(added),
    changed: shown(changed),
    pending: shown(pending),
    missing: shown(missing),
    total: shown(total),
  });
}

export function McpServersCard(props: { report: ReporterLike }) {
  const onReadFailure = useMemo(() => props.report('mcp.servers-read'), [props.report]);
  const onWriteFailure = useMemo(() => props.report('mcp.servers-write'), [props.report]);
  const [readFailure, setReadFailure] = useReadFailure();
  const [writeFailure, setWriteFailure] = useState<Failure | null>(null);
  const [searchInput, setSearchInput] = useState('');
  const [query, setQuery] = useState('');
  const [enabledFilter, setEnabledFilter] = useState<boolean | null>(null);
  const [busyId, setBusyId] = useState<string | null>(null);
  const [editor, setEditor] = useState<McpServerView | null | undefined>(undefined);
  const [saving, setSaving] = useState(false);
  const [tested, setTested] = useState<Record<string, TestNotice>>({});
  const [synced, setSynced] = useState<Record<string, string>>({});
  const [toolsServer, setToolsServer] = useState<McpServerView | null>(null);
  const [form] = Form.useForm<EditorValues>();

  const fetchPage = useCallback(
    (current: number, size: number) =>
      listMcpServers(current, size, { q: query, enabled: enabledFilter }),
    [enabledFilter, query],
  );

  const read = usePagedRead<McpServerView>({
    fetch: fetchPage,
    onFailure: (next) => {
      setReadFailure(next);
      onReadFailure(next);
    },
  });

  // A delete or a stricter filter can leave the requested page past the last page. The server answer tells
  // us the new page count; clamp once, and let the normal effect fetch the corrected page.
  useEffect(() => {
    if (read.page === null) return;
    const last = Math.max(1, read.page.pages);
    if (read.pageNo > last) {
      read.setPageNo(last);
    }
  }, [read.page, read.pageNo, read.setPageNo]);

  const clearWriteFailure = useCallback(() => {
    setWriteFailure(null);
    onWriteFailure(null);
  }, [onWriteFailure]);

  const runAction = useCallback(
    async (id: string, action: () => Promise<unknown | Failure>): Promise<unknown | null> => {
      setBusyId(id);
      const answer = await action();
      setBusyId(null);
      if (isFailure(answer)) {
        setWriteFailure(answer);
        onWriteFailure(answer);
        return null;
      }
      clearWriteFailure();
      return answer;
    },
    [clearWriteFailure, onWriteFailure],
  );

  const openCreate = useCallback(() => {
    setEditor(null);
  }, []);

  const openEdit = useCallback((server: McpServerView) => {
    setEditor(server);
  }, []);

  const closeEditor = useCallback(() => {
    setEditor(undefined);
    form.resetFields();
  }, [form]);

  const save = useCallback(
    async (values: EditorValues) => {
      const body = bodyOf(values.mcpServer);
      if (isFailure(body)) {
        setWriteFailure(body);
        return;
      }
      setSaving(true);
      const answer =
        editor === null || editor === undefined
          ? await createMcpServer(body)
          : await updateMcpServer(editor.id, body);
      setSaving(false);
      if (isFailure(answer)) {
        setWriteFailure(answer);
        onWriteFailure(answer);
        return;
      }
      clearWriteFailure();
      setEditor(undefined);
      form.resetFields();
      await read.reload();
    },
    [clearWriteFailure, editor, form, onWriteFailure, read.reload],
  );

  const remove = useCallback(
    async (server: McpServerView) => {
      const answer = await runAction(server.id, () => deleteMcpServer(server.id));
      if (answer === null) return;
      if (toolsServer?.id === server.id) setToolsServer(null);
      await read.reload();
    },
    [read.reload, runAction, toolsServer?.id],
  );

  const toggleEnabled = useCallback(
    async (server: McpServerView) => {
      const answer = await runAction(server.id, () =>
        updateMcpServer(server.id, withEnabled(server, !server.enabled)),
      );
      if (answer === null) return;
      await read.reload();
    },
    [read.reload, runAction],
  );

  const test = useCallback(
    async (server: McpServerView) => {
      const answer = await runAction(server.id, () => testMcpServer(server.id));
      if (answer === null) return;
      const result = answer as McpConnectionTestView;
      setTested((current) => ({
        ...current,
        [server.id]: {
          ok: result.ok,
          category: result.category,
          toolCount: result.toolCount,
        },
      }));
    },
    [runAction],
  );

  const sync = useCallback(
    async (server: McpServerView) => {
      const answer = await runAction(server.id, () => syncMcpServerTools(server.id));
      if (answer === null) return;
      setSynced((current) => ({
        ...current,
        [server.id]: syncSummary(answer as McpToolSyncResult),
      }));
      await read.reload();
    },
    [read.reload, runAction],
  );

  const columns: TableProps<McpServerView>['columns'] = useMemo(
    () => [
      {
        title: t('mcp.servers.column.name'),
        dataIndex: 'name',
        key: 'name',
        width: 190,
        render: (name: string, row) => (
          <Space orientation="vertical" size={2} align="start">
            <Typography.Text strong className="lp-mcp-name">
              {name}
            </Typography.Text>
            {row.description ? (
              <Typography.Text type="secondary" className="lp-mcp-description">
                {row.description}
              </Typography.Text>
            ) : null}
          </Space>
        ),
      },
      {
        title: t('mcp.servers.column.url'),
        dataIndex: 'url',
        key: 'url',
        width: 260,
        render: (url: string) => (
          <span className="lp-mcp-url">
            <Typography.Text strong>{hostOf(url)}</Typography.Text>
            <Typography.Text type="secondary" className="lp-mcp-url-full">
              {url}
            </Typography.Text>
          </span>
        ),
      },
      {
        title: t('mcp.servers.column.state'),
        dataIndex: 'enabled',
        key: 'enabled',
        width: 110,
        render: (enabled: boolean) => (
          <Tag color={enabled ? 'green' : 'default'}>
            {enabled ? t('mcp.servers.enabled') : t('mcp.servers.disabled')}
          </Tag>
        ),
      },
      {
        title: t('mcp.servers.column.review'),
        key: 'review',
        width: 190,
        render: (_, row) => {
          const total = row.totalToolCount;
          const approved = row.approvedToolCount;
          const percent = total === 0 ? 0 : Math.min(100, Math.round((approved / total) * 100));
          return (
            <span className="lp-mcp-progress">
              {total === 0 ? (
                <Typography.Text type="secondary">{t('mcp.servers.progressEmpty')}</Typography.Text>
              ) : (
                <>
                  <Progress
                    percent={percent}
                    size="small"
                    aria-label={t('mcp.servers.reviewProgress')}
                  />
                  <Typography.Text type="secondary">
                    {t('mcp.servers.progressText', { approved, total })}
                  </Typography.Text>
                </>
              )}
              {row.pendingToolCount > 0 ? (
                <Typography.Text type="secondary">
                  {t('mcp.servers.pendingCount', { count: row.pendingToolCount })}
                </Typography.Text>
              ) : null}
              {row.missingToolCount > 0 ? (
                <Typography.Text type="secondary">
                  {t('mcp.servers.missingCount', { count: row.missingToolCount })}
                </Typography.Text>
              ) : null}
            </span>
          );
        },
      },
      {
        title: t('mcp.servers.column.updated'),
        dataIndex: 'updatedAtEpochMillis',
        key: 'updatedAtEpochMillis',
        width: 180,
        render: (at: number) => when(at),
      },
      {
        title: t('system.column.actions'),
        key: 'actions',
        width: 360,
        render: (_, row) => (
          <Flex vertical gap={6} align="start">
            <Space size={4} wrap className="lp-mcp-actions">
              <Button
                size="small"
                icon={<EditOutlined aria-hidden="true" />}
                onClick={() => openEdit(row)}
              >
                {t('common.edit')}
              </Button>
              <Button size="small" onClick={() => void test(row)} loading={busyId === row.id}>
                {t('mcp.action.test')}
              </Button>
              <Button
                size="small"
                icon={<ToolOutlined aria-hidden="true" />}
                onClick={() => setToolsServer(row)}
              >
                {t('mcp.servers.tools')}
              </Button>
              <Button size="small" onClick={() => void sync(row)} loading={busyId === row.id}>
                {t('mcp.servers.sync')}
              </Button>
              <Popconfirm
                title={
                  row.enabled
                    ? t('mcp.servers.disable.confirmTitle')
                    : t('mcp.servers.enable.confirmTitle')
                }
                description={row.enabled ? t('mcp.servers.disable.body') : undefined}
                okText={row.enabled ? t('mcp.servers.disable') : t('mcp.servers.enable')}
                cancelText={t('common.cancel')}
                onConfirm={() => void toggleEnabled(row)}
              >
                <Button size="small" disabled={busyId === row.id}>
                  {row.enabled ? t('mcp.servers.disable') : t('mcp.servers.enable')}
                </Button>
              </Popconfirm>
              <Popconfirm
                title={t('mcp.servers.delete.confirmTitle', { name: row.name })}
                description={t('mcp.servers.delete.confirmBody')}
                okText={t('common.delete')}
                okButtonProps={{ danger: true }}
                cancelText={t('common.cancel')}
                onConfirm={() => void remove(row)}
              >
                <Button
                  size="small"
                  danger
                  icon={<DeleteOutlined aria-hidden="true" />}
                  disabled={busyId === row.id}
                >
                  {t('common.delete')}
                </Button>
              </Popconfirm>
            </Space>
            {tested[row.id] ? (
              <Typography.Text
                type={tested[row.id]?.ok ? 'success' : 'warning'}
                role="status"
                aria-live="polite"
              >
                {t('mcp.servers.testResult', {
                  category: t(TEST_CATEGORY_KEYS[tested[row.id]?.category ?? 'UNREACHABLE']),
                  count: tested[row.id]?.toolCount ?? '—',
                })}
              </Typography.Text>
            ) : null}
            {synced[row.id] ? (
              <Typography.Text type="secondary" role="status" aria-live="polite">
                {synced[row.id]}
              </Typography.Text>
            ) : null}
          </Flex>
        ),
      },
    ],
    [busyId, openEdit, remove, sync, test, tested, toggleEnabled, synced],
  );

  const editorOpen = editor !== undefined;
  const editorTitle = editor === null ? t('mcp.servers.createTitle') : t('mcp.servers.editTitle');

  return (
    <Flex vertical gap={8} style={{ width: '100%', minWidth: 0 }}>
      <InlineFailures
        failures={[readFailure, editorOpen ? null : writeFailure]}
        onRetry={() => void read.reload()}
      />
      <div className="lp-mcp-toolbar">
        <Button type="primary" icon={<PlusOutlined />} onClick={openCreate}>
          {t('mcp.servers.create')}
        </Button>
        <Input.Search
          className="lp-mcp-search"
          allowClear
          value={searchInput}
          onChange={(event) => {
            setSearchInput(event.target.value);
            if (event.target.value === '') {
              setQuery('');
              read.setPageNo(1);
            }
          }}
          onSearch={(value) => {
            setQuery(value.trim());
            read.setPageNo(1);
          }}
          placeholder={t('mcp.servers.search')}
          aria-label={t('mcp.servers.search')}
          // The compact search button is icon-only; the visually hidden label gives screen readers the
          // same name the input already carries.
          enterButton={
            <>
              <span className="lp-visually-hidden">{t('mcp.servers.search')}</span>
              <SearchOutlined aria-hidden="true" />
            </>
          }
        />
        <Select<string>
          allowClear
          aria-label={t('mcp.servers.filterEnabled')}
          placeholder={t('mcp.servers.filterEnabled')}
          value={enabledFilter === null ? undefined : String(enabledFilter)}
          style={{ minWidth: 150 }}
          onChange={(value) => {
            setEnabledFilter(value === undefined ? null : value === 'true');
            read.setPageNo(1);
          }}
          options={[
            { value: 'true', label: t('mcp.servers.enabled') },
            { value: 'false', label: t('mcp.servers.disabled') },
          ]}
        />
        <Button icon={<ReloadOutlined aria-hidden="true" />} onClick={() => void read.reload()}>
          {t('common.refresh')}
        </Button>
      </div>

      <ReadableTable<McpServerView>
        tableId="mcp-servers"
        rowKey="id"
        size="small"
        loading={read.loading}
        reading={read.page?.records ?? null}
        unreadText={t('mcp.servers.unread')}
        emptyText={
          query !== '' || enabledFilter !== null
            ? t('mcp.servers.filterEmpty')
            : t('mcp.servers.empty')
        }
        columns={columns}
        pagination={false}
        scroll={{ x: 1280 }}
        tableLabelKey="mcp.servers.tableLabel"
      />
      <PageBar
        page={read.page}
        marginTop={0}
        onChange={(current, size) => {
          read.setPageSize(size);
          read.setPageNo(current);
        }}
      />

      <Drawer
        title={editorTitle}
        open={editorOpen}
        onClose={closeEditor}
        size={560}
        destroyOnHidden
        className="lp-mcp-drawer"
        footer={
          <Space>
            <Button onClick={closeEditor}>{t('common.cancel')}</Button>
            <Button type="primary" loading={saving} onClick={() => form.submit()}>
              {t('common.save')}
            </Button>
          </Space>
        }
      >
        {writeFailure ? (
          <div style={{ marginBottom: 'var(--lp-space-3)' }}>
            <InlineFailures failures={[writeFailure]} onRetry={() => setWriteFailure(null)} />
          </div>
        ) : null}
        <Form<EditorValues>
          key={editor === null ? 'mcp-server-new' : `mcp-server-${editor?.id ?? 'closed'}`}
          form={form}
          name="mcp-server-form"
          layout="vertical"
          onFinish={(values) => void save(values)}
          initialValues={editor == null ? emptyEditor() : editorValues(editor)}
          preserve={false}
        >
          <Form.Item
            name={['mcpServer', 'name']}
            label={t('mcp.servers.field.name')}
            rules={[
              { required: true, whitespace: true, message: t('mcp.servers.required') },
              { max: 128 },
            ]}
          >
            <Input maxLength={128} autoComplete="off" />
          </Form.Item>
          <Form.Item
            name={['mcpServer', 'description']}
            label={t('mcp.servers.field.description')}
            rules={[{ max: 500 }]}
          >
            <Input.TextArea rows={3} maxLength={500} showCount />
          </Form.Item>
          <Form.Item
            name={['mcpServer', 'url']}
            label={t('mcp.servers.field.url')}
            rules={[
              { required: true, whitespace: true, message: t('mcp.servers.required') },
              {
                validator: async (_, value?: string) => {
                  const raw = value?.trim() ?? '';
                  if (raw === '') return;
                  let parsed: URL;
                  try {
                    parsed = new URL(raw);
                  } catch {
                    throw new Error(t('mcp.servers.urlInvalid'));
                  }
                  if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') {
                    throw new Error(t('mcp.servers.urlInvalid'));
                  }
                },
              },
            ]}
          >
            <Input maxLength={1000} autoComplete="off" placeholder="https://mcp.example.com/mcp" />
          </Form.Item>
          <Form.Item
            name={['mcpServer', 'headers']}
            label={t('mcp.servers.field.headers')}
            extra={
              <Typography.Text type="secondary" className="lp-mcp-editor-hint">
                {t('mcp.servers.headersHint')}
              </Typography.Text>
            }
            validateTrigger={['onBlur', 'onChange']}
            rules={[
              {
                validator: async (_, value?: string) => {
                  const raw = value?.trim() ?? '';
                  if (raw === '' || raw === 'null') return;
                  try {
                    const parsed = JSON.parse(raw) as unknown;
                    if (
                      parsed !== null &&
                      (typeof parsed !== 'object' ||
                        Array.isArray(parsed) ||
                        Object.values(parsed).some((entry) => typeof entry !== 'string'))
                    ) {
                      throw new Error('not a string map');
                    }
                  } catch {
                    throw new Error(t('mcp.servers.headers.invalidObject'));
                  }
                },
              },
            ]}
          >
            <Input.TextArea
              rows={5}
              autoComplete="off"
              spellCheck={false}
              placeholder={'{\n  "Authorization": "Bearer <secret>"\n}'}
            />
          </Form.Item>
          {editor?.hasHeaders ? (
            <Alert
              type="info"
              showIcon
              title={t('mcp.servers.headersConfigured', {
                names: editor.headerNames.join(', ') || '—',
              })}
              style={{ marginBottom: 'var(--lp-space-4)' }}
            />
          ) : null}
          <Form.Item
            name={['mcpServer', 'requestTimeoutMillis']}
            label={t('mcp.servers.field.timeout')}
            rules={[{ required: true }]}
          >
            <InputNumber min={5000} max={120000} step={1000} style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item
            name={['mcpServer', 'enabled']}
            label={t('mcp.servers.field.enabled')}
            valuePropName="checked"
          >
            <Switch />
          </Form.Item>
        </Form>
      </Drawer>

      {toolsServer === null ? null : (
        <McpServerToolsDrawer
          server={toolsServer}
          report={props.report}
          onClose={() => setToolsServer(null)}
          onChanged={async () => {
            await read.reload();
          }}
        />
      )}
    </Flex>
  );
}

type ReporterLike = (owner: string) => (failure: Failure | null) => void;
