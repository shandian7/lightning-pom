// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Select, Space, Typography } from 'antd';
import { useMemo } from 'react';
import type { Agent } from '../api/api';
import { InlineFailures } from '../components/InlineFailures';
import { PageBar } from '../components/PageBar';
import { ReadableTable } from '../components/ReadableTable';
import { ScreenHead } from '../components/ScreenHead';
import { useHashRoute } from '../hooks/useHashRoute';
import { ReadStamp } from '../hooks/useLiveRefresh';
import { localeTag, t } from '../i18n/i18n';
import { Can } from '../permissions/PermissionProvider';
import { scrollToTop } from '../utils/scroll';
import { AgentsChartsCard } from './agents/AgentsChartsCard';
import { agentStatusOf } from './agents/agentStatus';
import { agentsColumns } from './agents/agentsColumns';
import { BatchDrawer } from './agents/BatchDrawer';
import { EnrollModal } from './agents/EnrollModal';
import { MachineDetail, machineSectionOf } from './agents/MachineDetail';
import { useAgentsScreen } from './agents/useAgentsScreen';
export { instructionStateKey, runningEmptyKey } from './agents/runKeys';
export { agentStatusOf, matchesAgentStatus } from './agents/agentStatus';

export function AgentsScreen() {
  const { segments, navigate } = useHashRoute('agents');
  const roster = useAgentsScreen(segments, navigate);
  const {
    selectedIds,
    setSelectedIds,
    labels,
    labelFilter,
    setLabelFilter,
    readFailures,
    agents,
    setPageNo,
    setPageSize,
    loading,
    refresh,
    lastReadAt,
    stale,
    labelOptions,
    statusFilter,
    visibleAgents,
    loadLabels,
    filtered,
    clearFilters,
  } = roster;

  // The label scan is the one O(rows × labels) walk on this screen, and it reruns on every poll-driven
  // rerender; memoized here against its own inputs. The column descriptors are memoized against the
  // locale tag - they hold catalogue sentences, and a language switch has to rebuild them.
  const locale = localeTag();
  const columns = useMemo(
    () =>
      agentsColumns({
        onOpen: (row: Agent) => {
          navigate(`${row.id}/overview`);
          scrollToTop();
        },
      }),
    [locale, navigate],
  );

  // `filter` is this screen's own route vocabulary, not a machine id; treating it as a detail would
  // send the home attention links into a non-existent machine page.
  const detailId = segments[1] !== undefined && segments[1] !== 'filter' ? segments[1] : null;
  if (detailId !== null) {
    const initialAgent = agents?.records.find((agent) => agent.id === detailId) ?? null;
    return (
      <>
        <ScreenHead code="shell.code.agents" title="nav.agents" />
        <MachineDetail
          agentId={detailId}
          initialAgent={initialAgent}
          section={machineSectionOf(segments[2])}
          onSection={(next) => {
            navigate(`${detailId}/${next}`, true);
            scrollToTop();
          }}
          onBack={() => {
            navigate('');
            scrollToTop();
          }}
        />
      </>
    );
  }

  return (
    <>
      <ScreenHead code="shell.code.agents" title="nav.agents" />
      <AgentsChartsCard labels={labels} agents={agents} />

      <Card
        title={t('nav.agents')}
        extra={
          <Space size={8} wrap>
            <Select
              size="small"
              allowClear
              aria-label={t('agents.statusFilter')}
              placeholder={t('agents.statusFilter')}
              style={{ minWidth: 150 }}
              value={statusFilter ?? undefined}
              onChange={(value) => {
                const next = agentStatusOf(value);
                navigate(next === null ? '' : `filter/${next}`, true);
              }}
              options={[
                { value: 'stale', label: t('agents.status.stale') },
                { value: 'never-seen', label: t('agents.status.neverSeen') },
              ]}
            />
            <Select
              size="small"
              allowClear
              aria-label={t('agents.labelFilter')}
              placeholder={t('agents.labelFilter')}
              style={{ minWidth: 150 }}
              value={labelFilter}
              onOpenChange={(open) => {
                if (open) {
                  void loadLabels();
                }
              }}
              onChange={(value) => setLabelFilter(value)}
              options={labelOptions.map((value) => ({ value, label: value }))}
            />
            <ReadStamp lastReadAt={lastReadAt} stale={stale} />
            <Button
              size="small"
              icon={<ReloadOutlined />}
              loading={loading}
              onClick={() => void refresh()}
            >
              {t('common.refresh')}
            </Button>
            <Button
              size="small"
              type="primary"
              disabled={selectedIds.length === 0}
              onClick={() => roster.setBatchOpen(true)}
            >
              {t('batch.open', { count: selectedIds.length })}
            </Button>
            <Can button="agents.enroll">
              <Button size="small" onClick={() => roster.setEnrollOpen(true)}>
                {t('agents.enroll')}
              </Button>
            </Can>
          </Space>
        }
      >
        <InlineFailures
          failures={[readFailures.roster, readFailures.labels]}
          onRetry={() => {
            void loadLabels();
            void refresh();
          }}
        />
        {/* The list endpoint has no label parameter, so the filter reads only the loaded page. Saying so
            keeps the count honest: the total is the server's, the matches are this page's, and the two
            numbers must never be allowed to blur into one. */}
        {filtered && agents !== null ? (
          <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
            {t(statusFilter === null ? 'agents.filterScoped' : 'agents.statusFilterScoped', {
              matched: visibleAgents.length,
              total: agents.records.length,
            })}
          </Typography.Text>
        ) : null}
        <ReadableTable<Agent>
          tableId="agents-roster"
          tableLabelKey="nav.agents"
          toolbarExtra={
            <PageBar
              page={agents}
              marginTop={0}
              onChange={(current, size) => {
                setPageNo(current);
                setPageSize(size);
              }}
            />
          }
          rowKey="id"
          size="small"
          pagination={false}
          loading={loading}
          scroll={{ x: 900 }}
          rowSelection={{
            selectedRowKeys: selectedIds,
            onChange: (keys) => setSelectedIds(keys as string[]),
            getCheckboxProps: (row) => ({ disabled: row.revokedAtEpochMillis !== null }),
          }}
          columns={columns}
          reading={agents === null ? null : visibleAgents}
          unreadText={t('common.loadingAgents')}
          emptyText={
            filtered && visibleAgents.length === 0 ? (
              <Space orientation="vertical" size={8}>
                <Typography.Text>
                  {t(statusFilter === null ? 'agents.filterNoMatch' : 'agents.statusFilterNoMatch')}
                </Typography.Text>
                <Button size="small" onClick={clearFilters}>
                  {t('common.clearFilter')}
                </Button>
              </Space>
            ) : agents?.records.length === 0 ? (
              <Can button="agents.enroll">
                <Button
                  size="small"
                  icon={<PlusOutlined />}
                  onClick={() => roster.setEnrollOpen(true)}
                >
                  {t('agents.enroll')}
                </Button>
              </Can>
            ) : (
              t('common.noAgents')
            )
          }
        />
      </Card>
      <BatchDrawer
        open={roster.batchOpen}
        agents={(agents?.records ?? []).filter((agent) => selectedIds.includes(agent.id))}
        onRemoveAgent={(agentId) =>
          setSelectedIds((current) => current.filter((id) => id !== agentId))
        }
        onClose={() => roster.setBatchOpen(false)}
      />
      <EnrollModal open={roster.enrollOpen} onClose={() => roster.setEnrollOpen(false)} />
    </>
  );
}
