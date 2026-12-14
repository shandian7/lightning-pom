import { ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Col, Empty, Row, Segmented, Space, Typography } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  isFailure,
  readMetricHistory,
  type Agent,
  type MetricHistoryView,
  type MetricKind,
  type MetricPointView,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { localeTag } from '../../i18n/i18n';
import { t } from '../../i18n/i18n';
import { useReadFailure } from '../../hooks/useReadFailure';

type WindowKey = '1h' | '6h' | '24h' | '7d';

const WINDOWS: Record<WindowKey, number> = {
  '1h': 60 * 60 * 1000,
  '6h': 6 * 60 * 60 * 1000,
  '24h': 24 * 60 * 60 * 1000,
  '7d': 7 * 24 * 60 * 60 * 1000,
};

const CHART_METRICS = [
  { kind: 'CPU', label: 'agents.metrics.cpu' },
  { kind: 'MEMORY', label: 'agents.metrics.memory' },
  { kind: 'DISK', label: 'agents.metrics.disk' },
] as const;

/**
 * The machine panel's history tab (M13a-4).
 *
 * <p>It asks the control plane for 5-minute buckets over one of four windows and draws one line per resource.
 * Empty is a real answer: a window with no samples says so and draws nothing, rather than inventing a flat
 * zero line. The realtime cards are untouched; this is the historical view.
 */
export function MetricHistoryCard(props: { agent: Agent; report: Reporter }) {
  // The reporter is a fresh closure each render; the ref keeps the load effect from looping on it.
  const readReporter = useRef(props.report('agent-metrics'));
  readReporter.current = props.report('agent-metrics');
  const [windowKey, setWindowKey] = useState<WindowKey>('1h');
  const [history, setHistory] = useState<MetricHistoryView | null>(null);
  const [readFailure, setReadFailure] = useReadFailure();
  const [loading, setLoading] = useState(true);
  const [range, setRange] = useState<{ from: number; to: number } | null>(null);

  // Switching windows quickly fires overlapping reads; only the newest may write the chart.
  const seqRef = useRef(0);

  const load = useCallback(async () => {
    const seq = ++seqRef.current;
    setLoading(true);
    const to = Date.now();
    const from = to - WINDOWS[windowKey];
    setRange({ from, to });
    const answer = await readMetricHistory(props.agent.id, from, to, '5m');
    if (seq !== seqRef.current) {
      return;
    }
    setLoading(false);
    if (isFailure(answer)) {
      setReadFailure(answer);
      readReporter.current(escalatedFailure([answer]));
      return;
    }
    setReadFailure(null);
    readReporter.current(null);
    setHistory(answer);
  }, [props.agent.id, windowKey, setReadFailure]);

  useEffect(() => {
    void load();
  }, [load]);

  return (
    <Card
      title={t('agents.metrics.title')}
      extra={
        <Space size={8}>
          <Segmented
            size="small"
            value={windowKey}
            onChange={(value) => setWindowKey(value as WindowKey)}
            options={[
              { value: '1h', label: t('agents.metrics.window1h') },
              { value: '6h', label: t('agents.metrics.window6h') },
              { value: '24h', label: t('agents.metrics.window24h') },
              { value: '7d', label: t('agents.metrics.window7d') },
            ]}
          />
          <Button
            size="small"
            icon={<ReloadOutlined />}
            loading={loading}
            onClick={() => void load()}
          >
            {t('common.refresh')}
          </Button>
        </Space>
      }
    >
      <InlineFailures failures={[readFailure]} onRetry={() => void load()} />
      <Typography.Text type="secondary">
        {range === null
          ? ''
          : t('agents.metrics.range', {
              from: new Date(range.from).toLocaleString(localeTag()),
              to: new Date(range.to).toLocaleString(localeTag()),
            })}
      </Typography.Text>
      <Row gutter={[16, 16]} style={{ marginTop: 'var(--lp-space-3)' }}>
        {CHART_METRICS.map((metric) => (
          <Col key={metric.kind} xs={24} md={8}>
            <MetricChart
              title={t(metric.label)}
              kind={metric.kind}
              points={history?.points ?? []}
              from={range?.from ?? 0}
              to={range?.to ?? 1}
            />
          </Col>
        ))}
      </Row>
      {!loading && history !== null && history.points.length === 0 ? (
        <Empty
          image={Empty.PRESENTED_IMAGE_SIMPLE}
          description={t('agents.metrics.empty')}
          style={{ marginTop: 'var(--lp-space-4)' }}
        />
      ) : null}
    </Card>
  );
}

function MetricChart(props: {
  title: string;
  kind: MetricKind;
  points: MetricPointView[];
  from: number;
  to: number;
}) {
  const series = props.points
    .map((point) => {
      const value = point.metrics.find((metric) => metric.metric === props.kind);
      return value === undefined ? null : { at: point.atEpochMillis, value: value.avg };
    })
    .filter((point): point is { at: number; value: number } => point !== null);

  if (series.length === 0) {
    return (
      <Card size="small" title={props.title}>
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('agents.metrics.noSamples')} />
      </Card>
    );
  }

  const values = series.map((point) => point.value);
  const minimum = Math.min(...values);
  const maximum = Math.max(...values);
  const span = maximum - minimum || 1;
  const width = 600;
  const height = 140;
  const top = 12;
  const bottom = 128;
  const xOf = (at: number) =>
    props.to === props.from ? 0 : ((at - props.from) / (props.to - props.from)) * width;
  const yOf = (value: number) => bottom - ((value - minimum) / span) * (bottom - top);
  const line = series
    .map((point) => `${xOf(point.at).toFixed(1)},${yOf(point.value).toFixed(1)}`)
    .join(' ');
  // The chart can be asked to draw an empty read; the latest-value chip then has nothing to show.
  const last = series.at(-1);

  return (
    <Card
      size="small"
      title={props.title}
      extra={<span>{last === undefined ? '—' : `${last.value.toFixed(1)}%`}</span>}
    >
      <svg
        viewBox={`0 0 ${width} ${height}`}
        width="100%"
        height={height}
        role="img"
        aria-label={t('agents.metrics.chartAria', { metric: props.title })}
        preserveAspectRatio="none"
      >
        {[top, (top + bottom) / 2, bottom].map((y) => (
          <line
            key={y}
            x1={0}
            x2={width}
            y1={y}
            y2={y}
            stroke="currentColor"
            strokeOpacity={0.12}
          />
        ))}
        <polyline fill="none" stroke="currentColor" strokeWidth={2} points={line} />
      </svg>
      <Space size={12} style={{ fontSize: 'var(--lp-font-xs)' }}>
        <Typography.Text type="secondary">
          {t('agents.metrics.min', { value: minimum.toFixed(1) })}
        </Typography.Text>
        <Typography.Text type="secondary">
          {t('agents.metrics.max', { value: maximum.toFixed(1) })}
        </Typography.Text>
      </Space>
    </Card>
  );
}
