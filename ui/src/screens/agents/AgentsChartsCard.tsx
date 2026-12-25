// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Card, Col, Row } from 'antd';
import type { Agent, AgentLabel, Page } from '../../api/api';
import { FleetByLabelChart, HeartbeatChart } from '../../components/charts/HomeCharts';
import { t } from '../../i18n/i18n';

export function AgentsChartsCard(props: { labels: AgentLabel[]; agents: Page<Agent> | null }) {
  if (!(props.labels.length > 0 || (props.agents !== null && props.agents.records.length > 0))) {
    return null;
  }
  // With no machines and no labels the two charts were two empty placeholders side by side inside
  // one card; the roster card below already carries the empty state and the enrollment action, so
  // the distribution card only appears once it has something to plot.
  return (
    <Card title={t('agents.charts.title')}>
      <Row gutter={[16, 16]}>
        <Col xs={24} lg={12}>
          <FleetByLabelChart labels={props.labels} />
        </Col>
        <Col xs={24} lg={12}>
          <HeartbeatChart agents={props.agents?.records ?? []} staleMinutes={15} />
        </Col>
      </Row>
    </Card>
  );
}
