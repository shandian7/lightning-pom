import { ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Col, Row, Select, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  isFailure,
  listAgentLabels,
  listAgents,
  type Agent,
  type AgentLabel,
  type Failure,
  type Page,
} from '../api/api';
import { when } from '../utils/time';
import { PageBar } from '../components/PageBar';
import { ReadableTable } from '../components/ReadableTable';
import { InlineFailures } from '../components/InlineFailures';
import { escalatedFailure } from '../components/failurePolicy';
import { useHashRoute } from '../hooks/useHashRoute';
import { usePagedRead } from '../hooks/usePagedRead';
import type { Reporter } from '../components/FailureAlert';
import { t, localeTag } from '../i18n/i18n';
import { ReadStamp, useLiveRefresh } from '../hooks/useLiveRefresh';
import { Can } from '../permissions/PermissionProvider';
import { BatchDrawer } from './agents/BatchDrawer';
import { EnrollModal } from './agents/EnrollModal';
import { FleetByLabelChart, HeartbeatChart } from '../components/charts/HomeCharts';
import { MachineDetail, machineSectionOf } from './agents/MachineDetail';
export { instructionStateKey, runningEmptyKey } from './agents/runKeys';

/**
 * Which sentence an empty command mirror gets. The two empties are different facts: a machine that promised
 * a report and has nothing running, and a machine that never promised one and may be running something the
 * platform cannot see. Exported so the choice can be asked without rendering the panel.
 */
/**
 * Which sentence a filed stop instruction gets. DELIVERED says the frame went out, not that the command
 * stopped, so it carries its own caveat rather than a green tick that reads as "done". Exported so the choice
 * can be asked without rendering the panel.
 */

export function AgentsScreen(props: { report: Reporter }) {
  // The reporter is a fresh closure each render; the ref keeps the label loader from looping on it.
  const readReporter = useRef(props.report('agents'));
  readReporter.current = props.report('agents');
  const { segments, navigate } = useHashRoute('agents');
  const [selectedIds, setSelectedIds] = useState<string[]>([]);
  const [batchOpen, setBatchOpen] = useState(false);
  const [enrollOpen, setEnrollOpen] = useState(false);
  const [labels, setLabels] = useState<AgentLabel[]>([]);
  const [labelFilter, setLabelFilter] = useState<string | undefined>();

  // The roster and the labels are two reads with two answers: a refused one stays beside the table it
  // belongs to, while a session-level refusal (401, unreachable, password change) still travels to the
  // shell. Successful data is kept - one refused read never blanks the other.
  const [readFailures, setReadFailures] = useState<{ roster?: Failure; labels?: Failure }>({});
  const readFailuresRef = useRef<{ roster?: Failure; labels?: Failure }>({});
  const noteReadFailure = useCallback((key: 'roster' | 'labels', failure: Failure | null) => {
    const next = { ...readFailuresRef.current };
    if (failure === null) {
      delete next[key];
    } else {
      next[key] = failure;
    }
    readFailuresRef.current = next;
    setReadFailures(next);
    readReporter.current(escalatedFailure(Object.values(next)));
  }, []);

  // A fresh read can retire rows the operator still has selected; the selection is re-synced after
  // the page settles, rather than letting stale ids ride into the batch drawer.
  const syncSelection = useCallback((answer: Page<Agent>) => {
    setSelectedIds((current) => current.filter((id) => answer.records.some((a) => a.id === id)));
  }, []);

  const {
    page: agents,
    pageNo,
    setPageNo,
    pageSize,
    setPageSize,
    loading,
    reload,
  } = usePagedRead<Agent>({
    fetch: listAgents,
    onFailure: (failure) => noteReadFailure('roster', failure),
    onLoaded: syncSelection,
  });

  const labelsLoaded = useRef(false);
  const loadLabels = useCallback(async () => {
    if (labelsLoaded.current) {
      return;
    }
    labelsLoaded.current = true;
    const answer = await listAgentLabels();
    if (isFailure(answer)) {
      labelsLoaded.current = false;
      noteReadFailure('labels', answer);
      return;
    }
    noteReadFailure('labels', null);
    setLabels(answer);
  }, [noteReadFailure]);

  // The fleet chart reads the same labels as the filter, so they are loaded with the screen rather than
  // only when an operator opens the filter.
  useEffect(() => {
    void loadLabels();
  }, [loadLabels]);

  // The label scan is the one O(rows × labels) walk on this screen, and it reruns on every poll-driven
  // rerender; memoized here against its own inputs. The column descriptors are memoized against the
  // locale tag - they hold catalogue sentences, and a language switch has to rebuild them.
  const locale = localeTag();
  const labelOptions = useMemo(
    () => Array.from(new Set(labels.map((label) => `${label.key}=${label.value}`))).sort(),
    [labels],
  );
  const visibleAgents = useMemo(
    () =>
      (agents?.records ?? []).filter(
        (agent) =>
          labelFilter === undefined ||
          labels.some(
            (label) => label.agentId === agent.id && `${label.key}=${label.value}` === labelFilter,
          ),
      ),
    [agents, labels, labelFilter],
  );

  const { refresh, lastReadAt, stale } = useLiveRefresh(reload, {
    subject: `${pageNo}:${pageSize}`,
  });

  const columns: TableProps<Agent>['columns'] = useMemo(
    () => [
      { title: t('common.name'), dataIndex: 'name', key: 'name' },
      {
        title: t('common.version'),
        dataIndex: 'agentVersion',
        key: 'agentVersion',
        render: (v: string | null, agent) => (
          <Space size={4} wrap>
            {v ?? '—'}
            {agent.versionMatches === false ? (
              <Tag color="red">{t('agents.versionMismatch')}</Tag>
            ) : null}
          </Space>
        ),
      },
      {
        title: t('common.lastHeartbeat'),
        dataIndex: 'lastSeenAtEpochMillis',
        key: 'lastSeenAt',
        render: (v: string | null) => when(v),
      },
      {
        title: t('common.status'),
        dataIndex: 'revokedAtEpochMillis',
        key: 'revokedAt',
        render: (_: string | null, row: Agent) =>
          row.revokedAtEpochMillis !== null ? (
            <Tag>{t('common.revokedAt', { at: when(row.revokedAtEpochMillis) })}</Tag>
          ) : (
            <Tag color="green">{t('common.active')}</Tag>
          ),
      },
      {
        title: t('common.actions'),
        key: 'open',
        render: (_: unknown, row: Agent) => (
          <Button
            size="small"
            onClick={() => {
              navigate(`${row.id}/overview`);
              window.scrollTo({ top: 0 });
            }}
            disabled={row.revokedAtEpochMillis !== null}
          >
            {t('agents.open')}
          </Button>
        ),
      },
    ],
    [locale, navigate],
  );

  const detailId = segments[1] ?? null;
  if (detailId !== null) {
    const initialAgent = agents?.records.find((agent) => agent.id === detailId) ?? null;
    return (
      <MachineDetail
        agentId={detailId}
        initialAgent={initialAgent}
        section={machineSectionOf(segments[2])}
        onSection={(next) => {
          navigate(`${detailId}/${next}`, true);
          window.scrollTo({ top: 0, behavior: 'smooth' });
        }}
        onBack={() => {
          navigate('');
          window.scrollTo({ top: 0 });
        }}
        report={props.report}
      />
    );
  }

  const filtered = labelFilter !== undefined;

  return (
    <>
      <Card title={t('agents.charts.title')}>
        <Row gutter={[16, 16]}>
          <Col xs={24} lg={12}>
            <FleetByLabelChart labels={labels} />
          </Col>
          <Col xs={24} lg={12}>
            <HeartbeatChart agents={agents?.records ?? []} staleMinutes={15} />
          </Col>
        </Row>
      </Card>

      <Card
        title={t('nav.agents')}
        extra={
          <Space size={8} wrap>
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
              onClick={() => setBatchOpen(true)}
            >
              {t('batch.open', { count: selectedIds.length })}
            </Button>
            <Can button="agents.enroll">
              <Button size="small" onClick={() => setEnrollOpen(true)}>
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
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
            {t('agents.filterScoped', {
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
            filtered && visibleAgents.length === 0
              ? t('agents.filterNoMatch')
              : t('common.noAgents')
          }
        />
      </Card>
      <BatchDrawer
        open={batchOpen}
        agents={(agents?.records ?? []).filter((agent) => selectedIds.includes(agent.id))}
        onRemoveAgent={(agentId) =>
          setSelectedIds((current) => current.filter((id) => id !== agentId))
        }
        onClose={() => setBatchOpen(false)}
        report={props.report}
      />
      <EnrollModal open={enrollOpen} onClose={() => setEnrollOpen(false)} report={props.report} />
    </>
  );
}
