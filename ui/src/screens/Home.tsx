import {
  AlertOutlined,
  BuildOutlined,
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
  theme,
  Typography,
} from 'antd';
import { lazy, Suspense, useCallback, useState, type KeyboardEvent, type ReactNode } from 'react';
import {
  isFailure,
  listAgentLabels,
  listAlertDeliveries,
  listAlertRules,
  listAgents,
  readAuditHealth,
  readAuditTail,
  readOpsSummary,
  readUsage,
  type Agent,
  type AgentLabel,
  type AlertDeliveryView,
  type AlertRuleView,
  type AuditEntry,
  type AuditHealth,
  type Failure,
  type OpsSummary,
  type UsageView,
} from '../api/api';
import { InlineFailures } from '../components/InlineFailures';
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
type HomeRead =
  | 'summary'
  | 'usage'
  | 'agents'
  | 'labels'
  | 'rules'
  | 'deliveries'
  | 'entries'
  | 'chain';

function windowOf(value: string | undefined): number {
  const parsed = Number(value);
  return WINDOWS.includes(parsed as (typeof WINDOWS)[number]) ? parsed : 30;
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
 * The console's front page: the tenant's health, its week/month shape, and the two things an operator came
 * to look at - the fleet and the alerts.
 *
 * <p>Everything here is a read the console already had; the page's job is to put the answers next to each
 * other. A chart is a summary of one of those reads, so each card names the read it summarises and links to
 * the screen that owns it - a number on the front page is a door, not a destination.
 *
 * <p>The window is a hash segment (`#/home/7`), so a hand-over link carries it.
 */
export function HomeScreen(props: { report: Reporter }) {
  const onFailure = props.report('home');
  const onLiveFailure = props.report('home-live');
  const { segments, navigate } = useHashRoute('home');
  const windowDays = windowOf(segments[1]);
  // The KPI icons are text-level marks, so they take the text tokens rather than the seeds: those are the
  // steps the theme pins for contrast, and they already move between the light and dark ramps.
  const { token } = theme.useToken();

  const [summary, setSummary] = useState<OpsSummary | null>(null);
  const [usage, setUsage] = useState<UsageView | null>(null);
  const [agents, setAgents] = useState<Agent[] | null>(null);
  const [labels, setLabels] = useState<AgentLabel[] | null>(null);
  const [rules, setRules] = useState<AlertRuleView[] | null>(null);
  const [deliveries, setDeliveries] = useState<AlertDeliveryView[] | null>(null);
  const [entries, setEntries] = useState<AuditEntry[] | null>(null);
  const [chain, setChain] = useState<AuditHealth | null>(null);
  const [readFailures, setReadFailures] = useState<Partial<Record<HomeRead, Failure>>>({});
  const [loading, setLoading] = useState(true);
  const reloadFull = useCallback(async () => {
    setLoading(true);
    const [
      summaryAnswer,
      usageAnswer,
      agentsAnswer,
      labelsAnswer,
      rulesAnswer,
      deliveriesAnswer,
      tailAnswer,
      chainAnswer,
    ] = await Promise.all([
      readOpsSummary(15),
      readUsage(windowDays),
      listAgents(1, 200),
      listAgentLabels(),
      listAlertRules(1, 200),
      listAlertDeliveries(1, 200),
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
    if (isFailure(agentsAnswer)) {
      failures.agents = agentsAnswer;
    } else {
      setAgents(agentsAnswer.records);
    }
    if (isFailure(labelsAnswer)) {
      failures.labels = labelsAnswer;
    } else {
      setLabels(labelsAnswer);
    }
    if (isFailure(rulesAnswer)) {
      failures.rules = rulesAnswer;
    } else {
      setRules(rulesAnswer.records);
    }
    if (isFailure(deliveriesAnswer)) {
      failures.deliveries = deliveriesAnswer;
    } else {
      setDeliveries(deliveriesAnswer.records);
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
    const [summaryAnswer, deliveriesAnswer] = await Promise.all([
      readOpsSummary(15),
      listAlertDeliveries(1, 200),
    ]);
    if (!isFailure(summaryAnswer)) {
      setSummary(summaryAnswer);
    }
    if (!isFailure(deliveriesAnswer)) {
      setDeliveries(deliveriesAnswer.records);
    }
    const polled: Failure[] = [];
    if (isFailure(summaryAnswer)) {
      polled.push(summaryAnswer);
    }
    if (isFailure(deliveriesAnswer)) {
      polled.push(deliveriesAnswer);
    }
    onLiveFailure(escalatedFailure(polled));
    setReadFailures((current) => {
      const next = { ...current };
      if (isFailure(summaryAnswer)) {
        next.summary = summaryAnswer;
      } else {
        delete next.summary;
      }
      if (isFailure(deliveriesAnswer)) {
        next.deliveries = deliveriesAnswer;
      } else {
        delete next.deliveries;
      }
      return next;
    });
    return !isFailure(summaryAnswer) && !isFailure(deliveriesAnswer);
  }, [onLiveFailure]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reloadFull, {
    // Only a tenant with work in flight is worth polling; a settled front page is read on focus.
    subject: String(windowDays),
    active:
      (summary?.inFlightTransfers ?? 0) > 0 ||
      (deliveries?.some((delivery) => delivery.status === 'PENDING') ?? false),
    pollRead: pollActive,
  });

  const go = (tab: string, section?: string) => {
    window.location.hash = section === undefined ? `#/${tab}` : `#/${tab}/${section}`;
  };

  // A clickable KPI card is a link for a keyboard user too: Enter and Space fire the same navigation.
  const onKpiKeyDown = (event: KeyboardEvent, target: () => void) => {
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault();
      target();
    }
  };

  const activeAgents = summary === null ? null : summary.agents - summary.revokedAgents;
  const enabledRules = rules?.filter((rule) => rule.enabled).length ?? 0;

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
              navigate(`${value}`, true);
              window.scrollTo({ top: 0, behavior: 'smooth' });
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

      <Row gutter={[16, 16]} align="stretch">
        <Col xs={24} sm={12} lg={8} xl={4}>
          <Card
            size="small"
            className="lp-kpi-card"
            role="link"
            tabIndex={0}
            onClick={() => go('agents')}
            onKeyDown={(event) => onKpiKeyDown(event, () => go('agents'))}
          >
            <Pending loading={summary === null && loading}>
              <Statistic
                title={
                  <Space size={6}>
                    <ClusterOutlined style={{ color: token.colorTextTertiary }} />
                    {t('home.kpi.agents')}
                  </Space>
                }
                value={activeAgents ?? '—'}
                suffix={
                  summary === null ? undefined : (
                    <Typography.Text type="secondary" style={{ fontSize: 12, fontWeight: 400 }}>
                      / {summary.agents}
                    </Typography.Text>
                  )
                }
              />
            </Pending>
          </Card>
        </Col>
        <Col xs={24} sm={12} lg={8} xl={4}>
          <Card
            size="small"
            className="lp-kpi-card"
            role="link"
            tabIndex={0}
            onClick={() => go('agents')}
            onKeyDown={(event) => onKpiKeyDown(event, () => go('agents'))}
          >
            <Pending loading={summary === null && loading}>
              <Statistic
                title={
                  <Space size={6}>
                    <WarningOutlined
                      style={{
                        color:
                          (summary?.staleAgents ?? 0) > 0
                            ? token.colorErrorText
                            : token.colorTextTertiary,
                      }}
                    />
                    {t('home.kpi.staleAgents')}
                  </Space>
                }
                value={summary?.staleAgents ?? '—'}
              />
            </Pending>
          </Card>
        </Col>
        <Col xs={24} sm={12} lg={8} xl={4}>
          <Card
            size="small"
            className="lp-kpi-card"
            role="link"
            tabIndex={0}
            onClick={() => go('agents')}
            onKeyDown={(event) => onKpiKeyDown(event, () => go('agents'))}
          >
            <Pending loading={summary === null && loading}>
              <Statistic
                title={
                  <Space size={6}>
                    <SwapOutlined style={{ color: token.colorTextTertiary }} />
                    {t('home.kpi.transfers')}
                  </Space>
                }
                value={summary?.inFlightTransfers ?? '—'}
              />
            </Pending>
          </Card>
        </Col>
        <Col xs={24} sm={12} lg={8} xl={4}>
          <Card
            size="small"
            className="lp-kpi-card"
            role="link"
            tabIndex={0}
            onClick={() => go('alerts', 'rules')}
            onKeyDown={(event) => onKpiKeyDown(event, () => go('alerts', 'rules'))}
          >
            <Pending loading={rules === null && loading}>
              <Statistic
                title={
                  <Space size={6}>
                    <AlertOutlined style={{ color: token.colorTextTertiary }} />
                    {t('home.kpi.rules')}
                  </Space>
                }
                value={rules?.length ?? '—'}
              />
              <Typography.Text type="secondary" className="lp-kpi-note">
                {t('home.kpi.enabledRules', { count: enabledRules })}
              </Typography.Text>
            </Pending>
          </Card>
        </Col>
        <Col xs={24} sm={12} lg={8} xl={4}>
          <Card
            size="small"
            className="lp-kpi-card"
            role="link"
            tabIndex={0}
            onClick={() => go('builds', 'configs')}
            onKeyDown={(event) => onKpiKeyDown(event, () => go('builds', 'configs'))}
          >
            <Pending loading={usage === null && loading}>
              <Statistic
                title={
                  <Space size={6}>
                    <BuildOutlined style={{ color: token.colorTextTertiary }} />
                    {t('home.kpi.builds')}
                  </Space>
                }
                value={usage?.current.builds ?? '—'}
              />
            </Pending>
          </Card>
        </Col>
        <Col xs={24} sm={12} lg={8} xl={4}>
          <Card
            size="small"
            className="lp-kpi-card"
            role="link"
            tabIndex={0}
            onClick={() => go('audit', 'chain')}
            onKeyDown={(event) => onKpiKeyDown(event, () => go('audit', 'chain'))}
          >
            <Pending loading={chain === null && loading}>
              <Statistic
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
                  chain === null
                    ? '—'
                    : chain.intact
                      ? t('home.chain.intact')
                      : t('home.chain.broken')
                }
              />
            </Pending>
          </Card>
        </Col>
      </Row>

      <Card
        title={t('home.trend.title')}
        style={{ marginTop: 16 }}
        extra={
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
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

      <Row gutter={[16, 16]} style={{ marginTop: 16 }}>
        <Col xs={24} lg={12}>
          <Card
            title={t('home.fleet.title')}
            extra={
              <Button size="small" type="link" onClick={() => go('agents')}>
                {t('home.openAgents')}
              </Button>
            }
          >
            {agents === null || labels === null ? (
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
            {agents === null ? (
              <Pending loading={loading} rows={6}>
                <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('home.unread')} />
              </Pending>
            ) : (
              <LazyChart>
                <HeartbeatChart agents={agents} staleMinutes={summary?.staleMinutes ?? 15} />
              </LazyChart>
            )}
          </Card>
        </Col>
      </Row>

      <Row gutter={[16, 16]} style={{ marginTop: 16 }}>
        <Col xs={24} lg={12}>
          <Card
            title={t('home.alerts.title')}
            extra={
              <Button size="small" type="link" onClick={() => go('alerts', 'rules')}>
                {t('home.openAlerts')}
              </Button>
            }
          >
            {rules === null ? (
              <Pending loading={loading} rows={6}>
                <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('home.unread')} />
              </Pending>
            ) : (
              <LazyChart>
                <AlertSeverityChart rules={rules} />
              </LazyChart>
            )}
          </Card>
        </Col>
        <Col xs={24} lg={12}>
          <Card
            title={t('home.deliveries.title')}
            extra={
              <Button size="small" type="link" onClick={() => go('alerts', 'deliveries')}>
                {t('home.openDeliveries')}
              </Button>
            }
          >
            {deliveries === null ? (
              <Pending loading={loading} rows={6}>
                <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('home.unread')} />
              </Pending>
            ) : (
              <LazyChart>
                <DeliveryStatusChart deliveries={deliveries} />
              </LazyChart>
            )}
          </Card>
        </Col>
      </Row>

      <Card title={t('home.activity.title')} style={{ marginTop: 16 }}>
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
}
