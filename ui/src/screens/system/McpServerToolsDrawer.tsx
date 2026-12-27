// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Drawer, Flex, Select, Space } from 'antd';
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
import { useReport } from '../../components/FailureReporter';
import { PageBar } from '../../components/PageBar';
import { ReadableTable } from '../../components/ReadableTable';
import { usePagedRead } from '../../hooks/usePagedRead';
import { t } from '../../i18n/i18n';
import { McpToolDetailDrawer } from './McpToolDetailDrawer';
import { mcpToolColumns } from './mcpToolColumns';
import { REVIEW_KEYS, REVIEW_STATUSES, definitionChanged } from './mcpToolModel';
import './mcpServers.css';

export function McpServerToolsDrawer(props: {
  server: McpServerView | null;
  onClose: () => void;
  onChanged: () => void | Promise<void>;
}) {
  const serverId = props.server?.id ?? null;
  const onReadFailure = useReport('mcp.servers.tools-read');
  const onWriteFailure = useReport('mcp.servers.tools-write');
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

  const columns = useMemo(
    () =>
      mcpToolColumns({
        busyToolId,
        onInspect: setSelected,
        review,
      }),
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
            {...(presentFilter === null ? {} : { value: String(presentFilter) })}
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

      <McpToolDetailDrawer
        selected={selected}
        selectedChanged={selectedChanged}
        selectedWrite={selectedWrite}
        busyToolId={busyToolId}
        writeFailure={writeFailure}
        onClose={() => setSelected(null)}
        onClearWriteFailure={() => setWriteFailure(null)}
        review={review}
      />
    </Drawer>
  );
}
