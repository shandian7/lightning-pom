import type {
  AgentLabel,
  AlertSummary,
  AuditEntry,
  AuditHealth,
  Failure,
  OpsSummary,
  UsageView,
} from '../../api/api';

export type HomeRead = 'summary' | 'usage' | 'labels' | 'alertSummary' | 'entries' | 'chain';

export type HomeReadFailures = Partial<Record<HomeRead, Failure>>;

/** The six aggregate answers the home screen keeps in its container. */
export type HomeData = {
  summary: OpsSummary | null;
  usage: UsageView | null;
  labels: AgentLabel[] | null;
  alertSummary: AlertSummary | null;
  entries: AuditEntry[] | null;
  chain: AuditHealth | null;
  readFailures: HomeReadFailures;
  loading: boolean;
};
