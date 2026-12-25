// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { AlertSummary, AuditHealth, AuditEntry, OpsSummary, UsageView } from '../../api/api';
import { ActivityCard } from './ActivityCard';
import { KpiStrip } from './KpiStrip';

export function OverviewPanel(props: {
  loading: boolean;
  summary: OpsSummary | null;
  alertSummary: AlertSummary | null;
  usage: UsageView | null;
  chain: AuditHealth | null;
  entries: AuditEntry[] | null;
}) {
  return (
    <>
      <KpiStrip
        loading={props.loading}
        summary={props.summary}
        alertSummary={props.alertSummary}
        usage={props.usage}
        chain={props.chain}
      />
      <ActivityCard loading={props.loading} entries={props.entries} />
    </>
  );
}
