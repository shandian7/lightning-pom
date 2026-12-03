import {
  AlertOutlined,
  BuildOutlined,
  CheckCircleOutlined,
  ClusterOutlined,
  LinkOutlined,
  ReloadOutlined,
  SwapOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import {
  Button,
  Card,
  Col,
  Empty,
  Row,
  Segmented,
  Skeleton,
  Space,
  Statistic,
  Tabs,
  theme,
  Typography,
} from 'antd';
import { lazy, Suspense, useCallback, useEffect, useState, type ReactNode } from 'react';
import {
  isFailure,
  listAgentLabels,
  readAlertSummary,
  readAuditHealth,
  readAuditTail,
  readOpsSummary,
  readUsage,
  type AgentLabel,
  type AlertSummary,
  type AuditEntry,
  type AuditHealth,
  type Failure,
  type OpsSummary,
  type UsageView,
} from '../api/api';
import { InlineFailures } from '../components/InlineFailures';
import { scrollToTop } from '../utils/scroll';
import { ReadableTable } from '../components/ReadableTable';
import type { Reporter } from '../components/FailureAlert';
import { escalatedFailure } from '../components/failurePolicy';
import type { TableProps } from 'antd';
import { t } from '../i18n/i18n';
import { useHashRoute } from '../hooks/useHashRoute';
import { ReadStamp, useLiveRefresh } from '../hooks/useLiveRefresh';
import { when } from '../utils/time';

// The five charts are the only reason this screen pulls in the ECharts chunk (~133 kB gzip). Loading them
// statically put the library on the landing screen's critical path: the KPI row and the activity table waited
// behind a chart module they do not use. Each chart now arrives on its own behind a skeleton of the same
// height, so the numbers paint first and the canvases fill in.
const TrendChart = lazy(() =>
  import('../components/charts/HomeCharts').then((module) => ({ default: module.TrendChart })),
);
const FleetByLabelChart = lazy(() =>
  import('../components/charts/HomeCharts').then((module) => ({
    default: module.FleetByLabelChart,
  })),
);
const HeartbeatChart = lazy(() =>
  import('../components/charts/HomeCharts').then((module) => ({ default: module.HeartbeatChart })),
);
const AlertSeverityChart = lazy(() =>
  import('../components/charts/HomeCharts').then((module) => ({
    default: module.AlertSeverityChart,
  })),
);
const DeliveryStatusChart = lazy(() =>
  import('../components/charts/HomeCharts').then((module) => ({
    default: module.DeliveryStatusChart,
  })),
);

/** Holds a chart's place while its module loads, with the same skeleton the first read uses. */
function LazyChart(props: { children: ReactNode }) {
  return (
    <Suspense fallback={<Skeleton active title={false} paragraph={{ rows: 6 }} />}>
      {props.children}
    </Suspense>
  );
}

const WINDOWS = [7, 30] as const;
const PAGES = ['overview', 'charts'] as const;
type HomePage = (typeof PAGES)[number];
type HomeRead = 'summary' | 'usage' | 'labels' | 'alertSummary' | 'entries' | 'chain';

function windowOf(value: string | undefined): number {
  const parsed = Number(value);
  return WINDOWS.includes(parsed as (typeof WINDOWS)[number]) ? parsed : 30;
}

function pageOf(value: string | undefined): HomePage {
  return (PAGES as readonly string[]).includes(value ?? '') ? (value as HomePage) : 'overview';
}

/**
 * The first read of a card, before its answer lands: a skeleton that holds the card's height, not a spinner
 * and not an empty illustration that later jumps to data. Once loading settles, a still-null read is the
 * caller's own empty / unread state rather than a promise of data.
 */
function Pending(props: { loading: boolean; rows?: number; children: ReactNode }) {
  if (props.loading) {
    return <Skeleton active title={false} paragraph={{ rows: props.rows ?? 1 }} />;
  }
  return props.children;
}

/**
 * One KPI tile. The card is a native anchor rather than a Card with `role="link"`: a screen reader hears a
 * link, Enter activates it without a key handler, and the browser's own "open in a new tab" and "copy link"
 * work because the target is an `href` and not a callback.
 */
function KpiTile(props: {
  href: string;
  title: ReactNode;
  value: string | number;
  loading: boolean;
  suffix?: ReactNode;
  note?: ReactNode;
}) {
  return (
    <a className="lp-kpi-tile lp-kpi-link" href={props.href}>
      <Pending loading={props.loading}>
        <Statistic title={props.title} value={props.value} suffix={props.suffix} />
        {props.note}
      </Pending>
    </a>
  );
}

type AttentionSeverity = 'error' | 'warning' | 'info';

type AttentionItem = {
  key: string;
  severity: AttentionSeverity;
  href: string;
  title: string;
  count: number;
};

const SEVERITY_RANK: Record<AttentionSeverity, number> = { error: 0, warning: 1, info: 2 };

/**
 * The console's front page: what needs attention now, and then the tenant's shape.
 *
 * <p>The page used to open with six KPIs and five charts, which made an operator scroll past a week of
 * charts to find one dead delivery. It now leads with an answer to the only question that is urgent - is
 * anything wrong - and puts the charts behind a second tab. The first read is six aggregates, not two
 * hundred-row lists: a summary's cost must not grow with how much history a tenant has accumulated.
 *
 * <p>The window and the tab are hash segments (`#/home/30/charts`), so a hand-over link carries both, and
 * the page survives a reload on the tab an operator was reading.
 */
export function HomeScreen(props: { report: Reporter }) {
  const onFailure = props.report('home');
  const onLiveFailure = props.report('home-live');
  const { segments, navigate } = useHashRoute('home');
  const windowDays = windowOf(segments[1]);
  const page = pageOf(segments[2]);
  // The KPI icons are text-level marks, so they take the text tokens rather than the seeds: those are the
  // steps the theme pins for contrast, and they already move between the light and dark ramps.
  const { token } = theme.useToken();

  const [summary, setSummary] = useState<OpsSummary | null>(null);
  const [usage, setUsage] = useState<UsageView | null>(null);
  const [labels, setLabels] = useState<AgentLabel[] | null>(null);
  const [alertSummary, setAlertSummary] = useState<AlertSummary | null>(null);
  const [entries, setEntries] = useState<AuditEntry[] | null>(null);
  const [chain, setChain] = useState<AuditHealth | null>(null);
  const [readFailures, setReadFailures] = useState<Partial<Record<HomeRead, Failure>>>({});
  const [loading, setLoading] = useState(true);
  const reloadFull = useCallback(async () => {
    setLoading(true);
    const [summaryAnswer, usageAnswer, labelsAnswer, alertAnswer, tailAnswer, chainAnswer] =
      await Promise.all([
        readOpsSummary(15),
        readUsage(windowDays),
        listAgentLabels(),
        readAlertSummary(),
        readAuditTail(null, 12),
        readAuditHealth(),
      ]);
    const failures: Partial<Record<HomeRead, Failure>> = {};
    if (isFailure(summaryAnswer)) {
      failures.summary = summaryAnswer;
    } else {
      setSummary(summaryAnswer);
    }
    if (isFailure(usageAnswer)) {
      failures.usage = usageAnswer;
    } else {
      setUsage(usageAnswer);
    }
    if (isFailure(labelsAnswer)) {
      failures.labels = labelsAnswer;
    } else {
      setLabels(labelsAnswer);
    }
    if (isFailure(alertAnswer)) {
      failures.alertSummary = alertAnswer;
    } else {
      setAlertSummary(alertAnswer);
    }
    if (isFailure(tailAnswer)) {
      failures.entries = tailAnswer;
    } else {
      setEntries(tailAnswer.entries);
    }
    if (isFailure(chainAnswer)) {
      failures.chain = chainAnswer;
    } else {
      setChain(chainAnswer);
    }
    setReadFailures(failures);
    onFailure(escalatedFailure(Object.values(failures)));
    setLoading(false);
    return Object.keys(failures).length === 0;
  }, [onFailure, windowDays]);

  const pollActive = useCallback(async () => {
    const [summaryAnswer, alertAnswer] = await Promise.all([
      readOpsSummary(15),
      readAlertSummary(),
    ]);
    // A failed poll keeps the previous answer on screen: the numbers are older, not gone, and the failure
    // slot below says which one. Replacing them with dashes would make a transient read look like a fleet
    // that emptied.
    if (!isFailure(summaryAnswer)) {
      setSummary(summaryAnswer);
    }
    if (!isFailure(alertAnswer)) {
      setAlertSummary(alertAnswer);
    }
    const polled: Failure[] = [];
    if (isFailure(summaryAnswer)) {
      polled.push(summaryAnswer);
    }
    if (isFailure(alertAnswer)) {
      polled.push(alertAnswer);
    }
    onLiveFailure(escalatedFailure(polled));
    setReadFailures((current) => {
      const next = { ...current };
      if (isFailure(summaryAnswer)) {
        next.summary = summaryAnswer;
      } else {
        delete next.summary;
      }
      if (isFailure(alertAnswer)) {
        next.alertSummary = alertAnswer;
      } else {
        delete next.alertSummary;
      }
      return next;
    });
    return !isFailure(summaryAnswer) && !isFailure(alertAnswer);
  }, [onLiveFailure]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reloadFull, {
    // Only a tenant with work in flight is worth polling; a settled front page is read on focus. The
    // aggregates are the only reads a tick needs: the trend, the labels and the audit tail move on a scale
    // of days, not five seconds.
    subject: String(windowDays),
    active:
      (summary?.inFlightTransfers ?? 0) > 0 || (alertSummary?.deliveries.byStatus.PENDING ?? 0) > 0,
    pollRead: pollActive,
  });

  // A one-segment link from before this page had tabs stays valid, and a typo lands on the overview rather
  // than an empty body; either way the address bar is repaired to name the tab that is actually on screen.
  useEffect(() => {
    if (segments[2] !== page) {
      navigate(`${windowDays}/${page}`, true);
    }
  }, [segments, navigate, page, windowDays]);

  const selectPage = (next: string) => {
    navigate(`${windowDays}/${pageOf(next)}`, true);
    scrollToTop();
  };

  const activeAgents =
    summary === null
      ? null
      : Math.max(
          0,
          summary.agents -
            summary.revokedAgents -
            summary.neverSeenAgents -
            summary.heartbeatStaleAgents,
        );

  const attention: AttentionItem[] = [];
  if (chain !== null && !chain.intact) {
    attention.push({
      key: 'chain-broken',
      severity: 'error',
      href: '#/audit/chain',
      title: t('home.attention.chainBroken'),
      count: 1,
    });
  }
  if ((summary?.auditGaps ?? 0) > 0) {
    attention.push({
      key: 'audit-gaps',
      severity: 'error',
      href: '#/audit/ops',
      title: t('home.attention.auditGaps'),
      count: summary?.auditGaps ?? 0,
    });
  }
  if ((alertSummary?.deliveries.byStatus.DEAD ?? 0) > 0) {
    attention.push({
      key: 'dead-deliveries',
      severity: 'error',
      href: '#/alerts/deliveries/status/DEAD',
      title: t('home.attention.deadDeliveries'),
      count: alertSummary?.deliveries.byStatus.DEAD ?? 0,
    });
  }
  if ((summary?.stalledInFlightTransfers ?? 0) > 0) {
    attention.push({
      key: 'stalled-transfers',
      severity: 'warning',
      href: '#/audit/ops',
      title: t('home.attention.stalledTransfers'),
      count: summary?.stalledInFlightTransfers ?? 0,
    });
  }
  if ((summary?.heartbeatStaleAgents ?? 0) > 0) {
    attention.push({
      key: 'heartbeat-stale',
      severity: 'warning',
      href: '#/agents/filter/stale',
      title: t('home.attention.heartbeatStale'),
      count: summary?.heartbeatStaleAgents ?? 0,
    });
  }
  if ((summary?.neverSeenAgents ?? 0) > 0) {
    attention.push({
      key: 'never-seen',
      severity: 'warning',
      href: '#/agents/filter/never-seen',
      title: t('home.attention.neverSeen'),
      count: summary?.neverSeenAgents ?? 0,
    });
  }
  if ((alertSummary?.deliveries.byStatus.PENDING ?? 0) > 0) {
    attention.push({
      key: 'pending-deliveries',
      severity: 'info',
      href: '#/alerts/deliveries/status/PENDING',
      title: t('home.attention.pendingDeliveries'),
      count: alertSummary?.deliveries.byStatus.PENDING ?? 0,
    });
  }
  if (alertSummary !== null && alertSummary.rules.enabled === 0) {
    attention.push({
      key: 'no-enabled-rules',
      severity: 'info',
      href: '#/alerts/rules',
      title: t('home.attention.noEnabledRules'),
      count: 0,
    });
  }
  attention.sort((left, right) => SEVERITY_RANK[left.severity] - SEVERITY_RANK[right.severity]);

  // The three reads the attention card is built from. If one failed, the card may only say "incomplete":
  // an empty list after a failed aggregate is not the same answer as an empty list after three successful
  // ones, and showing "nothing needs attention" would be a lie the operator could act on.
  const attentionIncomplete =
    readFailures.summary !== undefined ||
    readFailures.alertSummary !== undefined ||
    readFailures.chain !== undefined;

  const activityColumns: TableProps<AuditEntry>['columns'] = [
    {
      title: t('chain.occurredAt'),
      dataIndex: 'occurredAtEpochMillis',
      key: 'at',
      width: 170,
      render: when,
    },
    { title: t('chain.actor'), dataIndex: 'actor', key: 'actor', width: 180, ellipsis: true },
    { title: t('chain.action'), dataIndex: 'action', key: 'action', ellipsis: true },
    { title: t('chain.target'), dataIndex: 'target', key: 'target', ellipsis: true },
  ];

  const following = (
    <Card className="lp-attention-card" title={t('home.attention.title')}>
      {loading && summary === null && alertSummary === null && chain === null ? (
        <Skeleton active title={false} paragraph={{ rows: 2 }} />
      ) : (
        <>
          {attentionIncomplete ? (
            <Typography.Text type="warning" className="lp-attention-incomplete">
              {t('home.attention.incomplete')}
            </Typography.Text>
          ) : null}
          {attention.length > 0 ? (
            <div className="lp-attention-list">
              {attention.map((item) => (
                <a
                  key={item.key}
                  className={`lp-attention-item lp-attention-item--${item.severity}`}
                  href={item.href}
                >
                  <span className="lp-attention-dot" aria-hidden="true" />
                  <span className="lp-attention-title">{item.title}</span>
                  <span className="lp-attention-count">{item.count}</span>
                </a>
              ))}
            </div>
          ) : attentionIncomplete ? null : (
            <div className="lp-attention-clear">
              <CheckCircleOutlined />
              {t('home.attention.none')}
            </div>
          )}
        </>
      )}
    </Card>
  );

  const kpiRow = (
    <div className="lp-kpi-strip">
      <KpiTile
        href="#/agents"
        loading={summary === null && loading}
        title={
          <Space size={6}>
            <ClusterOutlined style={{ color: token.colorTextTertiary }} />
            {t('home.kpi.agents')}
          </Space>
        }
        value={activeAgents ?? '—'}
        suffix={
          summary === null ? undefined : (
            <Typography.Text
              type="secondary"
              style={{ fontSize: 'var(--lp-font-xs)', fontWeight: 400 }}
            >
              / {summary.agents}
            </Typography.Text>
          )
        }
      />
      <KpiTile
        href="#/agents"
        loading={summary === null && loading}
        title={
          <Space size={6}>
            <WarningOutlined
              style={{
                color:
                  (summary?.heartbeatStaleAgents ?? 0) > 0
                    ? token.colorErrorText
                    : token.colorTextTertiary,
              }}
            />
            {t('home.kpi.staleAgents')}
          </Space>
        }
        value={summary?.heartbeatStaleAgents ?? '—'}
      />
      <KpiTile
        href="#/audit/ops"
        loading={summary === null && loading}
        title={
          <Space size={6}>
            <SwapOutlined style={{ color: token.colorTextTertiary }} />
            {t('home.kpi.transfers')}
          </Space>
        }
        value={summary?.inFlightTransfers ?? '—'}
      />
      <KpiTile
        href="#/alerts/rules"
        loading={alertSummary === null && loading}
        title={
          <Space size={6}>
            <AlertOutlined style={{ color: token.colorTextTertiary }} />
            {t('home.kpi.rules')}
          </Space>
        }
        value={alertSummary?.rules.total ?? '—'}
        note={
          alertSummary === null ? undefined : (
            <Typography.Text type="secondary" className="lp-kpi-note">
              {t('home.kpi.enabledRules', { count: alertSummary.rules.enabled })}
            </Typography.Text>
          )
        }
      />
      <KpiTile
        href="#/builds/configs"
        loading={usage === null && loading}
        title={
          <Space size={6}>
            <BuildOutlined style={{ color: token.colorTextTertiary }} />
            {t('home.kpi.builds')}
          </Space>
        }
        value={usage?.current.builds ?? '—'}
      />
      <KpiTile
        href="#/audit/chain"
        loading={chain === null && loading}
        title={
          <Space size={6}>
            <LinkOutlined
              style={{
                color:
                  chain === null
                    ? token.colorTextTertiary
                    : chain.intact
                      ? token.colorSuccessText
                      : token.colorErrorText,
              }}
            />
            {t('home.kpi.chain')}
          </Space>
        }
        value={
          chain === null ? '—' : chain.intact ? t('home.chain.intact') : t('home.chain.broken')
        }
      />
    </div>
  );

  const overview = (
    <>
      {kpiRow}
      <Card title={t('home.activity.title')} style={{ marginTop: 'var(--lp-space-4)' }}>
        {entries === null ? (
          <Pending loading={loading} rows={6}>
            <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('home.unread')} />
          </Pending>
        ) : (
          <ReadableTable<AuditEntry>
            tableId="home-activity"
            rowKey="seq"
            size="small"
            pagination={false}
            columns={activityColumns}
            reading={entries}
            emptyText={t('home.activity.empty')}
            scroll={{ x: 760 }}
          />
        )}
      </Card>
    </>
  );

  const charts = (
    <>
      <Card
        title={t('home.trend.title')}
        style={{ marginTop: 'var(--lp-space-4)' }}
        extra={
          <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
            {t('home.trend.explainer')}
          </Typography.Text>
        }
      >
        {usage === null ? (
          <Pending loading={loading} rows={6}>
            <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('home.unread')} />
          </Pending>
        ) : (
          <LazyChart>
            <TrendChart timeline={usage.timeline} days={windowDays} />
          </LazyChart>
        )}
      </Card>

      <Row gutter={[16, 16]} style={{ marginTop: 'var(--lp-space-4)' }}>
        <Col xs={24} lg={12}>
          <Card
            title={t('home.fleet.title')}
            extra={
              <Button size="small" type="link" href="#/agents">
                {t('home.openAgents')}
              </Button>
            }
          >
            {labels === null ? (
              <Pending loading={loading} rows={6}>
                <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('home.unread')} />
              </Pending>
            ) : (
              <LazyChart>
                <FleetByLabelChart labels={labels} />
              </LazyChart>
            )}
          </Card>
        </Col>
        <Col xs={24} lg={12}>
          <Card title={t('home.heartbeat.title')}>
            {summary === null ? (
              <Pending loading={loading} rows={6}>
                <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('home.unread')} />
              </Pending>
            ) : (
              <LazyChart>
                <HeartbeatChart
                  counts={{
                    active: activeAgents ?? 0,
                    stale: summary.heartbeatStaleAgents,
                    never: summary.neverSeenAgents,
                    revoked: summary.revokedAgents,
                  }}
                />
              </LazyChart>
            )}
          </Card>
        </Col>
      </Row>

      <Row gutter={[16, 16]} style={{ marginTop: 'var(--lp-space-4)' }}>
        <Col xs={24} lg={12}>
          <Card
            title={t('home.alerts.title')}
            extra={
              <Button size="small" type="link" href="#/alerts/rules">
                {t('home.openAlerts')}
              </Button>
            }
          >
            {alertSummary === null ? (
              <Pending loading={loading} rows={6}>
                <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('home.unread')} />
              </Pending>
            ) : (
              <LazyChart>
                <AlertSeverityChart counts={alertSummary.rules.bySeverity} />
              </LazyChart>
            )}
          </Card>
        </Col>
        <Col xs={24} lg={12}>
          <Card
            title={t('home.deliveries.title')}
            extra={
              <Button size="small" type="link" href="#/alerts/deliveries">
                {t('home.openDeliveries')}
              </Button>
            }
          >
            {alertSummary === null ? (
              <Pending loading={loading} rows={6}>
                <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('home.unread')} />
              </Pending>
            ) : (
              <LazyChart>
                <DeliveryStatusChart counts={alertSummary.deliveries.byStatus} />
              </LazyChart>
            )}
          </Card>
        </Col>
      </Row>
    </>
  );

  return (
    <>
      <div className="lp-page-head">
        <div>
          <span className="lp-page-code">{t('shell.code.home')}</span>
          <Typography.Title level={2} className="lp-page-title">
            {t('nav.home')}
          </Typography.Title>
        </div>
        <Space size={8} wrap>
          <Segmented
            size="small"
            value={windowDays}
            onChange={(value) => {
              navigate(`${value}/${page}`, true);
              scrollToTop();
            }}
            options={WINDOWS.map((days) => ({ label: t('home.window', { days }), value: days }))}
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
        </Space>
      </div>

      <InlineFailures failures={Object.values(readFailures)} onRetry={() => void refresh()} />

      {following}

      <Tabs
        className="lp-page-tabs"
        activeKey={page}
        onChange={selectPage}
        destroyOnHidden
        items={[
          { key: 'overview', label: t('home.tabs.overview'), children: overview },
          { key: 'charts', label: t('home.tabs.charts'), children: charts },
        ]}
      />
    </>
  );
}
