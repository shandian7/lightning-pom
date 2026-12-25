// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Card, Skeleton, Typography } from 'antd';
import { t } from '../../i18n/i18n';
import type { AlertSummary, AuditHealth, OpsSummary } from '../../api/api';
import type { HomeReadFailures } from './types';

type AttentionSeverity = 'error' | 'warning' | 'info';

type AttentionItem = {
  key: string;
  severity: AttentionSeverity;
  href: string;
  title: string;
  count: number;
};

const SEVERITY_RANK: Record<AttentionSeverity, number> = { error: 0, warning: 1, info: 2 };

function attentionItems(
  summary: OpsSummary | null,
  alertSummary: AlertSummary | null,
  chain: AuditHealth | null,
): AttentionItem[] {
  const items: AttentionItem[] = [];
  if (chain !== null && !chain.intact) {
    items.push({
      key: 'chain-broken',
      severity: 'error',
      href: '#/audit/chain',
      title: t('home.attention.chainBroken'),
      count: 1,
    });
  }
  if ((summary?.auditGaps ?? 0) > 0) {
    items.push({
      key: 'audit-gaps',
      severity: 'error',
      href: '#/audit/ops',
      title: t('home.attention.auditGaps'),
      count: summary?.auditGaps ?? 0,
    });
  }
  if ((alertSummary?.deliveries.byStatus.DEAD ?? 0) > 0) {
    items.push({
      key: 'dead-deliveries',
      severity: 'error',
      href: '#/alerts/deliveries/status/DEAD',
      title: t('home.attention.deadDeliveries'),
      count: alertSummary?.deliveries.byStatus.DEAD ?? 0,
    });
  }
  if ((summary?.stalledInFlightTransfers ?? 0) > 0) {
    items.push({
      key: 'stalled-transfers',
      severity: 'warning',
      href: '#/audit/ops',
      title: t('home.attention.stalledTransfers'),
      count: summary?.stalledInFlightTransfers ?? 0,
    });
  }
  if ((summary?.heartbeatStaleAgents ?? 0) > 0) {
    items.push({
      key: 'heartbeat-stale',
      severity: 'warning',
      href: '#/agents/filter/stale',
      title: t('home.attention.heartbeatStale'),
      count: summary?.heartbeatStaleAgents ?? 0,
    });
  }
  if ((summary?.neverSeenAgents ?? 0) > 0) {
    items.push({
      key: 'never-seen',
      severity: 'warning',
      href: '#/agents/filter/never-seen',
      title: t('home.attention.neverSeen'),
      count: summary?.neverSeenAgents ?? 0,
    });
  }
  if ((alertSummary?.deliveries.byStatus.PENDING ?? 0) > 0) {
    items.push({
      key: 'pending-deliveries',
      severity: 'info',
      href: '#/alerts/deliveries/status/PENDING',
      title: t('home.attention.pendingDeliveries'),
      count: alertSummary?.deliveries.byStatus.PENDING ?? 0,
    });
  }
  if (alertSummary !== null && alertSummary.rules.enabled === 0) {
    items.push({
      key: 'no-enabled-rules',
      severity: 'info',
      href: '#/alerts/rules',
      title: t('home.attention.noEnabledRules'),
      count: 0,
    });
  }
  return items.sort((left, right) => SEVERITY_RANK[left.severity] - SEVERITY_RANK[right.severity]);
}

export function AttentionList(props: {
  loading: boolean;
  summary: OpsSummary | null;
  alertSummary: AlertSummary | null;
  chain: AuditHealth | null;
  readFailures: HomeReadFailures;
}) {
  const attention = attentionItems(props.summary, props.alertSummary, props.chain);

  // The three reads the attention card is built from. If one failed, the card may only say "incomplete":
  // an empty list after a failed aggregate is not the same answer as an empty list after three successful
  // ones, and showing "nothing needs attention" would be a lie the operator could act on.
  const incomplete =
    props.readFailures.summary !== undefined ||
    props.readFailures.alertSummary !== undefined ||
    props.readFailures.chain !== undefined;

  // Anything an operator must act on - errors, warnings, and pending deliveries waiting on them. The
  // "no rules enabled" hint is not one of these: it belongs in the healthy line's own wording.
  const blocking = attention.filter(
    (item) => item.severity !== 'info' || item.key === 'pending-deliveries',
  );

  const firstReadPending =
    props.loading && props.summary === null && props.alertSummary === null && props.chain === null;

  if (!incomplete && !firstReadPending && blocking.length === 0) {
    const noRules = props.alertSummary !== null && props.alertSummary.rules.enabled === 0;
    return (
      <div className="lp-attention-bar" role="status">
        <span className="lp-attention-dot lp-attention-dot--ok" aria-hidden="true" />
        <span>
          {noRules ? t('home.attention.clearLineNoRules') : t('home.attention.clearLine')}
        </span>
        <a className="lp-attention-bar-action" href="#/alerts/rules">
          {t('home.attention.clearAction')}
        </a>
      </div>
    );
  }

  return (
    <Card className="lp-attention-card" title={t('home.attention.title')}>
      {firstReadPending ? (
        <Skeleton active title={false} paragraph={{ rows: 2 }} />
      ) : (
        <>
          {incomplete ? (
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
          ) : null}
        </>
      )}
    </Card>
  );
}
