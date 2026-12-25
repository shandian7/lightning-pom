// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Card, Col, Empty, Row, Skeleton, Typography } from 'antd';
import { lazy, Suspense, type ReactNode } from 'react';
import type { AgentLabel, AlertSummary, OpsSummary, UsageView } from '../../api/api';
import { t, type MessageKey } from '../../i18n/i18n';
import { activeAgentsOf } from './model';
import { Pending } from './Pending';

// The five charts are the only reason this screen pulls in the ECharts chunk (~133 kB gzip). Loading them
// statically put the library on the landing screen's critical path: the KPI row and the activity table waited
// behind a chart module they do not use. Each chart now arrives on its own behind a skeleton of the same
// height, so the numbers paint first and the canvases fill in.
const TrendChart = lazy(() =>
  import('../../components/charts/HomeCharts').then((module) => ({ default: module.TrendChart })),
);
const FleetByLabelChart = lazy(() =>
  import('../../components/charts/HomeCharts').then((module) => ({
    default: module.FleetByLabelChart,
  })),
);
const HeartbeatChart = lazy(() =>
  import('../../components/charts/HomeCharts').then((module) => ({
    default: module.HeartbeatChart,
  })),
);
const AlertSeverityChart = lazy(() =>
  import('../../components/charts/HomeCharts').then((module) => ({
    default: module.AlertSeverityChart,
  })),
);
const DeliveryStatusChart = lazy(() =>
  import('../../components/charts/HomeCharts').then((module) => ({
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

function UnreadOrChart(props: {
  loading: boolean;
  hasData: boolean;
  /** A next-step link under the empty answer, so a cold start reads as guidance, not a dead end. */
  guide?: { key: string; href: string };
  children: ReactNode;
}) {
  if (!props.hasData) {
    return (
      <Pending loading={props.loading} rows={6}>
        <div className="lp-chart-empty">
          <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('home.unread')} />
          {props.guide === undefined ? null : (
            <a href={props.guide.href}>{t(props.guide.key as MessageKey)}</a>
          )}
        </div>
      </Pending>
    );
  }
  return <LazyChart>{props.children}</LazyChart>;
}

export function ChartsPanel(props: {
  loading: boolean;
  windowDays: number;
  usage: UsageView | null;
  labels: AgentLabel[] | null;
  summary: OpsSummary | null;
  alertSummary: AlertSummary | null;
}) {
  const activeAgents = activeAgentsOf(props.summary);

  return (
    <>
      <Card
        className="lp-section-gap"
        title={t('home.trend.title')}
        extra={
          <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
            {t('home.trend.explainer')}
          </Typography.Text>
        }
      >
        <UnreadOrChart
          loading={props.loading}
          hasData={props.usage !== null}
          guide={{ key: 'home.chart.guide.trend', href: '#/builds' }}
        >
          {props.usage === null ? null : (
            <TrendChart timeline={props.usage.timeline} days={props.windowDays} />
          )}
        </UnreadOrChart>
      </Card>

      <Row gutter={[16, 16]} className="lp-section-gap">
        <Col xs={24} lg={12}>
          <Card
            title={t('home.fleet.title')}
            extra={
              <Button size="small" type="link" href="#/agents">
                {t('home.openAgents')}
              </Button>
            }
          >
            <UnreadOrChart
              loading={props.loading}
              hasData={props.labels !== null}
              guide={{ key: 'home.chart.guide.fleet', href: '#/agents' }}
            >
              {props.labels === null ? null : <FleetByLabelChart labels={props.labels} />}
            </UnreadOrChart>
          </Card>
        </Col>
        <Col xs={24} lg={12}>
          <Card title={t('home.heartbeat.title')}>
            <UnreadOrChart
              loading={props.loading}
              hasData={props.summary !== null}
              guide={{ key: 'home.chart.guide.heartbeat', href: '#/agents' }}
            >
              {props.summary === null ? null : (
                <HeartbeatChart
                  counts={{
                    active: activeAgents ?? 0,
                    stale: props.summary.heartbeatStaleAgents,
                    never: props.summary.neverSeenAgents,
                    revoked: props.summary.revokedAgents,
                  }}
                />
              )}
            </UnreadOrChart>
          </Card>
        </Col>
      </Row>

      <Row gutter={[16, 16]} className="lp-section-gap">
        <Col xs={24} lg={12}>
          <Card
            title={t('home.alerts.title')}
            extra={
              <Button size="small" type="link" href="#/alerts/rules">
                {t('home.openAlerts')}
              </Button>
            }
          >
            <UnreadOrChart
              loading={props.loading}
              hasData={props.alertSummary !== null}
              guide={{ key: 'home.chart.guide.alerts', href: '#/alerts/rules' }}
            >
              {props.alertSummary === null ? null : (
                <AlertSeverityChart counts={props.alertSummary.rules.bySeverity} />
              )}
            </UnreadOrChart>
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
            <UnreadOrChart
              loading={props.loading}
              hasData={props.alertSummary !== null}
              guide={{ key: 'home.chart.guide.deliveries', href: '#/alerts/channels' }}
            >
              {props.alertSummary === null ? null : (
                <DeliveryStatusChart counts={props.alertSummary.deliveries.byStatus} />
              )}
            </UnreadOrChart>
          </Card>
        </Col>
      </Row>
    </>
  );
}
