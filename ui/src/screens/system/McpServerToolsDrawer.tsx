import { LockOutlined, StopOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Descriptions,
  Drawer,
  Flex,
  Popconfirm,
  Select,
  Space,
  Tag,
  Typography,
} from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  isFailure,
  listMcpServerTools,
  reviewMcpTool,
  type Failure,
  type McpReviewStatus,
  type McpRiskClass,
  type McpServerView,
  type McpToolView,
} from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { PageBar } from '../../components/PageBar';
import { ReadableTable } from '../../components/ReadableTable';
import { usePagedRead } from '../../hooks/usePagedRead';
import { t, type MessageKey } from '../../i18n/i18n';
import { when } from '../../utils/time';
import './mcpServers.css';

const REVIEW_STATUSES: McpReviewStatus[] = ['PENDING', 'APPROVED', 'BLOCKED'];

const REVIEW_KEYS: Record<McpReviewStatus, MessageKey> = {
  PENDING: 'mcp.tools.review.PENDING',
  APPROVED: 'mcp.tools.review.APPROVED',
  BLOCKED: 'mcp.tools.review.BLOCKED',
};

const RISK_KEYS: Record<McpRiskClass, MessageKey> = {
  READ_ONLY: 'mcp.tools.risk.READ_ONLY',
  WRITE: 'mcp.tools.risk.WRITE',
};

function statusColor(status: McpReviewStatus): string {
  if (status === 'APPROVED') return 'green';
  if (status === 'BLOCKED') return 'red';
  return 'gold';
}

function definitionChanged(tool: McpToolView): boolean {
  if (!tool.present) return false;
  // Current sync clears the old approval digest when a definition changes. When a digest is retained and
  // differs, show the stronger explicit "previous approval invalid" warning as well.
  return (
    tool.approvedDefinitionSha256 !== null &&
    tool.approvedDefinitionSha256 !== tool.definitionSha256
  );
}

function pretty(value: unknown): string {
  if (value === null || value === undefined) return '—';
  if (typeof value === 'string') {
    const trimmed = value.trim();
    if (trimmed.startsWith('{') || trimmed.startsWith('[')) {
      try {
        return JSON.stringify(JSON.parse(trimmed), null, 2);
      } catch {
        return value;
      }
    }
    return value;
  }
  try {
    return JSON.stringify(value, null, 2);
  } catch {
    return String(value);
  }
}

function rawDefinition(tool: McpToolView): unknown {
  return tool.definition ?? tool.definitionJson ?? tool.inputSchema;
}

export function McpServerToolsDrawer(props: {
  server: McpServerView | null;
  report: (owner: string) => (failure: Failure | null) => void;
  onClose: () => void;
  onChanged: () => void | Promise<void>;
}) {
  const serverId = props.server?.id ?? null;
  const onReadFailure = useMemo(() => props.report('mcp.servers.tools-read'), [props.report]);
  const onWriteFailure = useMemo(() => props.report('mcp.servers.tools-write'), [props.report]);
  const [failure, setFailure] = useState<Failure | null>(null);
  const [writeFailure, setWriteFailure] = useState<Failure | null>(null);
  const [statusFilter, setStatusFilter] = useState<McpReviewStatus | null>(null);
  const [presentFilter, setPresentFilter] = useState<boolean | null>(null);
  const [busyToolId, setBusyToolId] = useState<string | null>(null);
  const [selected, setSelected] = useState<McpToolView | null>(null);

  const fetchTools = useCallback(
    (current: number, size: number) => {
      if (serverId === null) {
        return Promise.resolve({
          records: [],
          total: 0,
          size,
          current,
          pages: 0,
        });
      }
      return listMcpServerTools(serverId, current, size, {
        reviewStatus: statusFilter,
        present: presentFilter,
      });
    },
    [presentFilter, serverId, statusFilter],
  );

  const read = usePagedRead<McpToolView>({
    fetch: fetchTools,
    enabled: serverId !== null,
    onFailure: (next) => {
      setFailure(next);
      onReadFailure(next);
    },
  });

  useEffect(() => {
    setSelected(null);
    setWriteFailure(null);
    setStatusFilter(null);
    setPresentFilter(null);
    read.setPageNo(1);
    // Opening another server starts a fresh catalogue view, not the previous server's selection/filter.
  }, [serverId, read.setPageNo]);

  useEffect(() => {
    if (read.page === null) return;
    const last = Math.max(1, read.page.pages);
    if (read.pageNo > last) read.setPageNo(last);
  }, [read.page, read.pageNo, read.setPageNo]);

  const changeStatus = useCallback(
    (next: McpReviewStatus | null) => {
      setStatusFilter(next);
      read.setPageNo(1);
    },
    [read.setPageNo],
  );

  const changePresent = useCallback(
    (next: boolean | null) => {
      setPresentFilter(next);
      read.setPageNo(1);
    },
    [read.setPageNo],
  );

  const review = useCallback(
    async (tool: McpToolView, decision: 'APPROVED' | 'BLOCKED', risk: McpRiskClass | null) => {
      if (serverId === null) return;
      setBusyToolId(tool.id);
      const answer = await reviewMcpTool(serverId, tool.id, {
        decision,
        riskClass: risk,
      });
      setBusyToolId(null);
      if (isFailure(answer)) {
        setWriteFailure(answer);
        onWriteFailure(answer);
        return;
      }
      setWriteFailure(null);
      onWriteFailure(null);
      setSelected((current) => (current?.id === answer.id ? answer : current));
      const changed = await read.reload();
      if (changed) {
        await props.onChanged();
      }
    },
    [onWriteFailure, props.onChanged, read.reload, serverId],
  );

  const columns: TableProps<McpToolView>['columns'] = useMemo(
    () => [
      {
        title: t('mcp.tools.column.name'),
        dataIndex: 'toolName',
        key: 'toolName',
        render: (name: string, row) => (
          <Space orientation="vertical" size={2} align="start">
            <Typography.Text strong className="lp-mcp-tool-name">
              {name}
            </Typography.Text>
            {!row.present ? <Tag>{t('mcp.tools.missing')}</Tag> : null}
            {definitionChanged(row) ? (
              <Tag color="orange">{t('mcp.tools.definitionChanged')}</Tag>
            ) : row.reviewStatus === 'PENDING' ? (
              <Tag color="gold">{t('mcp.tools.pendingDefinition')}</Tag>
            ) : null}
          </Space>
        ),
      },
      {
        title: t('mcp.tools.column.review'),
        dataIndex: 'reviewStatus',
        key: 'reviewStatus',
        width: 150,
        render: (status: McpReviewStatus, row) => (
          <Space size={4} wrap>
            <Tag color={statusColor(status)}>{t(REVIEW_KEYS[status])}</Tag>
            {row.riskClass ? (
              <Typography.Text type="secondary">{t(RISK_KEYS[row.riskClass])}</Typography.Text>
            ) : null}
          </Space>
        ),
      },
      {
        title: t('mcp.tools.column.updated'),
        dataIndex: 'updatedAtEpochMillis',
        key: 'updatedAtEpochMillis',
        width: 180,
        render: (at: number) => when(at),
      },
      {
        title: t('system.column.actions'),
        key: 'actions',
        width: 230,
        render: (_, row) => {
          const changed = definitionChanged(row);
          const write = row.riskClass === 'WRITE';
          const approve = (
            <Popconfirm
              title={t('mcp.tools.approve.confirmTitle')}
              description={t('mcp.tools.approve.confirmBody')}
              okText={t('mcp.tools.approve.confirmOk')}
              cancelText={t('common.cancel')}
              onConfirm={() => void review(row, 'APPROVED', 'READ_ONLY')}
            >
              <Button
                size="small"
                type="primary"
                ghost
                disabled={!row.present || write}
                loading={busyToolId === row.id}
              >
                {t(changed ? 'mcp.tools.reapprove' : 'mcp.tools.approve')}
              </Button>
            </Popconfirm>
          );
          return (
            <Flex vertical gap={6} align="start">
              <Space size={4} wrap className="lp-mcp-actions">
                <Button size="small" onClick={() => setSelected(row)}>
                  {t('mcp.tools.inspect')}
                </Button>
                {row.reviewStatus === 'BLOCKED'
                  ? approve
                  : row.reviewStatus === 'APPROVED' && !changed
                    ? null
                    : approve}
                {row.reviewStatus === 'BLOCKED' ? null : (
                  <Popconfirm
                    title={t('mcp.tools.block.confirmTitle')}
                    description={t('mcp.tools.block.confirmBody')}
                    okText={t('mcp.tools.block.confirmOk')}
                    cancelText={t('common.cancel')}
                    onConfirm={() => void review(row, 'BLOCKED', null)}
                  >
                    <Button size="small" danger disabled={busyToolId === row.id}>
                      {t('mcp.tools.block')}
                    </Button>
                  </Popconfirm>
                )}
              </Space>
              {write ? (
                <Typography.Text type="warning" className="lp-mcp-write-hint">
                  <LockOutlined aria-hidden="true" /> {t('mcp.tools.writeUnavailable')}
                </Typography.Text>
              ) : null}
            </Flex>
          );
        },
      },
    ],
    [busyToolId, review],
  );

  const selectedChanged = selected === null ? false : definitionChanged(selected);
  const selectedWrite = selected?.riskClass === 'WRITE';

  return (
    <Drawer
      className="lp-mcp-drawer"
      title={t('mcp.tools.titleFor', { name: props.server?.name ?? '' })}
      open={props.server !== null}
      onClose={props.onClose}
      size={860}
      destroyOnHidden
      extra={
        <Button onClick={() => void read.reload()} disabled={serverId === null}>
          {t('common.refresh')}
        </Button>
      }
    >
      <Flex vertical gap={12} className="lp-mcp-tool-detail">
        <InlineFailures
          failures={[failure, selected === null ? writeFailure : null]}
          onRetry={() => void read.reload()}
        />
        <Space wrap>
          <Select<McpReviewStatus | null>
            allowClear
            aria-label={t('mcp.tools.filterStatus')}
            placeholder={t('mcp.tools.filterStatus')}
            value={statusFilter}
            onChange={changeStatus}
            style={{ minWidth: 170 }}
            options={REVIEW_STATUSES.map((status) => ({
              value: status,
              label: t(REVIEW_KEYS[status]),
            }))}
          />
          <Select<string>
            allowClear
            aria-label={t('mcp.tools.filterPresent')}
            placeholder={t('mcp.tools.filterPresent')}
            value={presentFilter === null ? undefined : String(presentFilter)}
            onChange={(value) => changePresent(value === undefined ? null : value === 'true')}
            style={{ minWidth: 170 }}
            options={[
              { value: 'true', label: t('mcp.tools.present') },
              { value: 'false', label: t('mcp.tools.missing') },
            ]}
          />
        </Space>
        <ReadableTable<McpToolView>
          tableId="mcp-server-tools"
          rowKey="id"
          size="small"
          tableUi={false}
          loading={read.loading}
          reading={read.page?.records ?? null}
          unreadText={t('mcp.tools.unread')}
          emptyText={
            statusFilter !== null || presentFilter !== null
              ? t('mcp.tools.filterEmpty')
              : t('mcp.tools.empty')
          }
          columns={columns}
          pagination={false}
          scroll={{ x: 760 }}
        />
        <PageBar
          page={read.page}
          marginTop={0}
          onChange={(current, size) => {
            read.setPageSize(size);
            read.setPageNo(current);
          }}
        />
      </Flex>

      <Drawer
        className="lp-mcp-drawer"
        title={selected?.toolName ?? t('mcp.tools.definition')}
        open={selected !== null}
        onClose={() => setSelected(null)}
        size={680}
        destroyOnHidden
      >
        {selected === null ? null : (
          <Flex vertical gap={16} className="lp-mcp-tool-detail">
            <InlineFailures failures={[writeFailure]} onRetry={() => setWriteFailure(null)} />
            {!selected.present ? (
              <Alert type="warning" showIcon title={t('mcp.tools.missingBody')} />
            ) : null}
            {selectedChanged ? (
              <Alert type="warning" showIcon title={t('mcp.tools.changedBody')} />
            ) : selected.reviewStatus === 'PENDING' ? (
              <Alert type="info" showIcon title={t('mcp.tools.pendingBody')} />
            ) : null}
            {selectedWrite ? (
              <Alert type="warning" showIcon title={t('mcp.tools.writeUnavailable')} />
            ) : null}
            <Descriptions column={1} size="small" bordered>
              <Descriptions.Item label={t('mcp.tools.column.review')}>
                <Space size={6} wrap>
                  <Tag color={statusColor(selected.reviewStatus)}>
                    {t(REVIEW_KEYS[selected.reviewStatus])}
                  </Tag>
                  {selected.riskClass ? t(RISK_KEYS[selected.riskClass]) : null}
                </Space>
              </Descriptions.Item>
              <Descriptions.Item label={t('mcp.tools.definitionSha')}>
                <span className="lp-mcp-hash">{selected.definitionSha256}</span>
              </Descriptions.Item>
              <Descriptions.Item label={t('mcp.tools.approvedSha')}>
                <span className="lp-mcp-hash">
                  {selected.approvedDefinitionSha256 ?? t('common.empty')}
                </span>
              </Descriptions.Item>
              <Descriptions.Item label={t('mcp.tools.lastSeen')}>
                {when(selected.lastSeenAtEpochMillis)}
              </Descriptions.Item>
              <Descriptions.Item label={t('mcp.tools.approvedAt')}>
                {when(selected.approvedAtEpochMillis)}
              </Descriptions.Item>
            </Descriptions>

            <section className="lp-mcp-tool-section">
              <Typography.Text strong>{t('mcp.tools.description')}</Typography.Text>
              <Typography.Paragraph className="lp-mcp-description">
                {selected.description || t('common.empty')}
              </Typography.Paragraph>
            </section>
            <section className="lp-mcp-tool-section">
              <Typography.Text strong>{t('mcp.tools.annotations')}</Typography.Text>
              <pre className="lp-mcp-code">{pretty(selected.annotations)}</pre>
            </section>
            <section className="lp-mcp-tool-section">
              <Typography.Text strong>{t('mcp.tools.schema')}</Typography.Text>
              <pre className="lp-mcp-code">{pretty(selected.inputSchema)}</pre>
            </section>
            <section className="lp-mcp-tool-section">
              <Typography.Text strong>{t('mcp.tools.definition')}</Typography.Text>
              <pre className="lp-mcp-code">{pretty(rawDefinition(selected))}</pre>
            </section>
            <Space wrap>
              <Popconfirm
                title={t('mcp.tools.approve.confirmTitle')}
                description={t('mcp.tools.approve.confirmBody')}
                okText={t('mcp.tools.approve.confirmOk')}
                cancelText={t('common.cancel')}
                onConfirm={() => void review(selected, 'APPROVED', 'READ_ONLY')}
                disabled={!selected.present || selectedWrite}
              >
                <Button
                  type="primary"
                  disabled={!selected.present || selectedWrite}
                  loading={busyToolId === selected.id}
                >
                  {t(selectedChanged ? 'mcp.tools.reapprove' : 'mcp.tools.approve')}
                </Button>
              </Popconfirm>
              {selected.reviewStatus === 'BLOCKED' ? null : (
                <Popconfirm
                  title={t('mcp.tools.block.confirmTitle')}
                  description={t('mcp.tools.block.confirmBody')}
                  okText={t('mcp.tools.block.confirmOk')}
                  cancelText={t('common.cancel')}
                  onConfirm={() => void review(selected, 'BLOCKED', null)}
                >
                  <Button danger icon={<StopOutlined aria-hidden="true" />}>
                    {t('mcp.tools.block')}
                  </Button>
                </Popconfirm>
              )}
            </Space>
            <Typography.Text type="secondary">
              {t('mcp.tools.approve.warningShort')}
            </Typography.Text>
          </Flex>
        )}
      </Drawer>
    </Drawer>
  );
}
