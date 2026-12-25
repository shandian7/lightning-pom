// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  AlertOutlined,
  BuildOutlined,
  ClusterOutlined,
  LinkOutlined,
  SwapOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import { Space, Statistic, theme, Typography } from 'antd';
import type { ReactNode } from 'react';
import type { AlertSummary, AuditHealth, OpsSummary, UsageView } from '../../api/api';
import { t } from '../../i18n/i18n';
import { activeAgentsOf } from './model';
import { Pending } from './Pending';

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

export function KpiStrip(props: {
  loading: boolean;
  summary: OpsSummary | null;
  alertSummary: AlertSummary | null;
  usage: UsageView | null;
  chain: AuditHealth | null;
}) {
  // The KPI icons are text-level marks, so they take the text tokens rather than the seeds: those are the
  // steps the theme pins for contrast, and they already move between the light and dark ramps.
  const { token } = theme.useToken();
  const activeAgents = activeAgentsOf(props.summary);
  const { summary, alertSummary, usage, chain, loading } = props;

  return (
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
        note={
          summary === null ? undefined : (
            <Typography.Text type="secondary" className="lp-kpi-note">
              {t('home.kpi.agentsNote')}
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
        note={
          summary === null ? undefined : (
            <Typography.Text type="secondary" className="lp-kpi-note">
              {t('home.kpi.staleAgentsNote')}
            </Typography.Text>
          )
        }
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
        note={
          summary === null ? undefined : (
            <Typography.Text type="secondary" className="lp-kpi-note">
              {t('home.kpi.transfersNote')}
            </Typography.Text>
          )
        }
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
        note={
          usage === null ? undefined : (
            <Typography.Text type="secondary" className="lp-kpi-note">
              {t('home.kpi.buildsNote')}
            </Typography.Text>
          )
        }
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
        note={
          chain === null ? undefined : (
            <Typography.Text type={chain.intact ? 'success' : 'danger'} className="lp-kpi-note">
              {chain.intact ? t('home.chain.verified') : t('home.chain.failed')}
            </Typography.Text>
          )
        }
      />
    </div>
  );
}
