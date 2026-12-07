import {
  HistoryOutlined,
  ReloadOutlined,
  RollbackOutlined,
  SafetyCertificateOutlined,
} from '@ant-design/icons';
import {
  Button,
  Card,
  Descriptions,
  Empty,
  InputNumber,
  Segmented,
  Space,
  Tag,
  Typography,
} from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useMemo, useRef, useState } from 'react';
import {
  isFailure,
  readAuditHealth,
  readAuditPage,
  readAuditTail,
  type AuditEntry,
  type AuditHealth,
  type Failure,
} from '../../api/api';
import { when } from '../../utils/time';
import { ActorName } from '../../components/ActorName';
import { actionLabel } from '../../components/auditLabels';
import { IdentifierText } from '../../components/IdentifierText';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { escalatedFailure } from '../../components/failurePolicy';
import type { Reporter } from '../../components/FailureAlert';
import { t } from '../../i18n/i18n';
import { ReadStamp, useLiveRefresh } from '../../hooks/useLiveRefresh';

const PAGE = 50;

type ChainMode = 'tail' | 'head';

/** The window as it stood before a jump, so "back" restores what was on screen rather than re-deriving it. */
type WindowSnapshot = {
  mode: ChainMode;
  entries: AuditEntry[];
  intact: boolean;
  brokenAtSeq: number | null;
  hasOlder: boolean;
  possiblyMore: boolean;
  unread: boolean;
  tailAnchor: number | null;
  headStart: number;
};

/**
 * Where the window in hand sits in the whole chain, in pages.
 *
 * <p>The count is derived, not stored: a page has no number of its own, only a seq range, so the segment is
 * `seq` measured from an end of the chain. From the head that end is fixed at 1. From the tail it is the top,
 * which the health walk only knows when it reached the end - a capped walk is a lower bound, not a total, and
 * this returns no tail segments rather than inventing one.
 */
function segmentReading(
  entries: AuditEntry[] | null,
  mode: ChainMode,
  health: AuditHealth | null,
  liveTail: boolean,
): { first: number; last: number; total: number | null } | null {
  if (entries === null || entries.length === 0) {
    return null;
  }
  let oldest = Number.MAX_SAFE_INTEGER;
  let newest = 0;
  for (const row of entries) {
    oldest = Math.min(oldest, row.seq);
    newest = Math.max(newest, row.seq);
  }
  const walked = health?.complete ? Math.max(health.events, newest) : null;
  const total = walked === null ? null : Math.ceil(walked / PAGE);
  if (mode === 'head') {
    const first = Math.max(1, Math.floor((oldest - 1) / PAGE) + 1);
    const last = Math.max(first, Math.floor((newest - 1) / PAGE) + 1);
    return { first, last, total };
  }
  // Without a completed walk the top of the chain is only known while the window is still anchored to it;
  // after a jump into the middle it would be a guess, and a wrong page number is worse than none.
  const top = walked ?? (liveTail ? newest : null);
  if (top === null) {
    return null;
  }
  const first = Math.max(1, Math.floor((top - newest) / PAGE) + 1);
  const last = Math.max(first, Math.floor((top - oldest) / PAGE) + 1);
  return { first, last, total };
}

/**
 * What the outside witness says, in the words of the verdict itself.
 *
 * <p>The chain walk answers whether every link still verifies against its predecessor, which a rewrite that
 * recomputed every hash after the edit passes. The anchor is the witness taken outside the database, and its
 * verdict is the one that can see that. The age is part of the answer rather than a detail of it: a
 * comparison made last week says what was true last week, and a stale one is never reported as current.
 */
function anchorVerdictReading(health: AuditHealth | null): string {
  if (health === null) {
    return '';
  }
  const verdict =
    health.anchorVerdict === 'INTACT'
      ? 'chain.anchorIntact'
      : health.anchorVerdict === 'CONTRADICTED'
        ? 'chain.anchorContradicted'
        : health.anchorVerdict === 'UNANCHORED'
          ? 'chain.anchorUnanchored'
          : health.anchorVerdict === 'DISABLED'
            ? 'chain.anchorDisabled'
            : 'chain.anchorUncompared';
  const age =
    health.anchorAgeMillis === null ? '' : t('chain.anchorAge', { age: health.anchorAgeMillis });
  const stale = health.anchorStale ? t('chain.anchorStale') : '';
  const problem =
    health.anchorProblem === null
      ? ''
      : t('chain.anchorProblem', { problem: health.anchorProblem });
  return t('chain.anchor', { verdict: t(verdict), age: age + stale }) + problem;
}

function segmentLabel(reading: { first: number; last: number; total: number | null }): string {
  const range =
    reading.first === reading.last ? `${reading.first}` : `${reading.first}–${reading.last}`;
  return reading.total === null
    ? t('chain.segmentNoTotal', { range })
    : t('chain.segment', { range, total: reading.total });
}

export function ChainCard(props: { report: Reporter }) {
  const onReadFailure = props.report('chain');
  const onOperationFailure = props.report('chain-op');
  const [mode, setMode] = useState<ChainMode>('tail');
  const [entries, setEntries] = useState<AuditEntry[] | null>(null);
  const [intact, setIntact] = useState(true);
  const [brokenAtSeq, setBrokenAtSeq] = useState<number | null>(null);
  const [hasOlder, setHasOlder] = useState(false);
  const [possiblyMore, setPossiblyMore] = useState(false);
  const [unread, setUnread] = useState(false);
  const [health, setHealth] = useState<AuditHealth | null>(null);
  const [readFailures, setReadFailures] = useState<{
    window?: Failure;
    health?: Failure;
  }>({});
  const readFailuresRef = useRef<{ window?: Failure; health?: Failure }>({});
  const noteRead = useCallback(
    (key: 'window' | 'health', failure: Failure | null) => {
      const next = { ...readFailuresRef.current };
      if (failure === null) {
        delete next[key];
      } else {
        next[key] = failure;
      }
      readFailuresRef.current = next;
      setReadFailures(next);
      onReadFailure(escalatedFailure(Object.values(next)));
    },
    [onReadFailure],
  );
  const [loading, setLoading] = useState(true);
  // A jump moves the cursor, not the window's size: the tail keeps reading backwards from the page that
  // ends at the jumped seq, and the head keeps walking forward from the segment that holds it.
  const [tailAnchor, setTailAnchor] = useState<number | null>(null);
  const [headStart, setHeadStart] = useState(0);
  const [jumpSeq, setJumpSeq] = useState<number | null>(null);
  // One level of undo is enough: a jump is a deliberate move, and "back" means the window the operator
  // left, not a session-long history.
  const [beforeJump, setBeforeJump] = useState<WindowSnapshot | null>(null);
  // The cursor for a page has to come from the window in hand at the moment of the click, not from the
  // closure of whichever render scheduled it: a refresh can land in between.
  const entriesRef = useRef(entries);
  entriesRef.current = entries;
  const pageInFlight = useRef(false);

  const reload = useCallback(async () => {
    setLoading(true);
    if (mode === 'head') {
      const [page, check] = await Promise.all([readAuditPage(headStart, PAGE), readAuditHealth()]);
      if (isFailure(page)) {
        noteRead('window', page);
        setUnread(true);
        setLoading(false);
        return false;
      }
      setEntries(page.entries);
      setIntact(page.intact);
      setBrokenAtSeq(page.brokenAtSeq);
      setPossiblyMore(page.possiblyMore);
      setUnread(false);
      noteRead('window', null);
      if (isFailure(check)) {
        noteRead('health', check);
      } else {
        noteRead('health', null);
        setHealth(check);
      }
      setLoading(false);
      return true;
    }
    const [tail, check] = await Promise.all([readAuditTail(tailAnchor, PAGE), readAuditHealth()]);
    if (isFailure(tail)) {
      noteRead('window', tail);
      setUnread(true);
      setLoading(false);
      return false;
    }
    // A refresh re-reads the window's own page; it must not discard the older pages the operator asked for. This
    // and loadOlder both update through the functional form, so whichever answer lands last composes with
    // the other instead of overwriting it.
    setEntries((current) => {
      if (current === null) {
        return tail.entries;
      }
      if (tail.entries.length === 0) {
        return current;
      }
      const oldestFresh = Math.min(...tail.entries.map((row) => row.seq));
      return [...tail.entries, ...current.filter((row) => row.seq < oldestFresh)];
    });
    setIntact(tail.intact);
    setBrokenAtSeq(tail.brokenAtSeq);
    setHasOlder(tail.hasOlder);
    setUnread(false);
    noteRead('window', null);
    if (isFailure(check)) {
      noteRead('health', check);
    } else {
      noteRead('health', null);
      setHealth(check);
    }
    setLoading(false);
    return true;
  }, [headStart, mode, noteRead, tailAnchor]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reload, { subject: mode });

  const loadOlder = useCallback(async () => {
    // The cursor is the oldest seq of the window in hand; the first request omits beforeSeq and the server
    // starts at its own Long.MAX_VALUE, which is a number this side cannot represent and must never invent.
    const held = entriesRef.current;
    if (held === null || held.length === 0) {
      onOperationFailure({
        kind: 'unknown',
        code: null,
        message: { key: 'chain.noCursor' },
        detail: { key: 'common.noRequestSent' },
      });
      return;
    }
    if (pageInFlight.current) {
      return;
    }
    pageInFlight.current = true;
    const oldest = held.reduce((min, row) => Math.min(min, row.seq), Number.MAX_SAFE_INTEGER);
    setLoading(true);
    try {
      const answer = await readAuditTail(oldest, PAGE);
      if (isFailure(answer)) {
        noteRead('window', answer);
      } else {
        setEntries((current) => {
          if (current === null) {
            return answer.entries;
          }
          const floor = current.reduce(
            (min, row) => Math.min(min, row.seq),
            Number.MAX_SAFE_INTEGER,
          );
          return [...current, ...answer.entries.filter((row) => row.seq < floor)];
        });
        setIntact(answer.intact);
        setBrokenAtSeq(answer.brokenAtSeq);
        setHasOlder(answer.hasOlder);
        noteRead('window', null);
      }
    } finally {
      pageInFlight.current = false;
      setLoading(false);
    }
  }, [noteRead, onOperationFailure]);

  const loadNext = useCallback(async () => {
    const held = entriesRef.current;
    if (held === null || held.length === 0) {
      onOperationFailure({
        kind: 'unknown',
        code: null,
        message: { key: 'chain.noCursor' },
        detail: { key: 'common.noRequestSent' },
      });
      return;
    }
    if (pageInFlight.current) {
      return;
    }
    pageInFlight.current = true;
    const newest = held.reduce((max, row) => Math.max(max, row.seq), 0);
    setLoading(true);
    try {
      const answer = await readAuditPage(newest, PAGE);
      if (isFailure(answer)) {
        noteRead('window', answer);
      } else {
        setEntries((current) => {
          if (current === null) {
            return answer.entries;
          }
          return [...current, ...answer.entries.filter((row) => row.seq > newest)];
        });
        setIntact(answer.intact);
        setBrokenAtSeq(answer.brokenAtSeq);
        setPossiblyMore(answer.possiblyMore);
        noteRead('window', null);
      }
    } finally {
      pageInFlight.current = false;
      setLoading(false);
    }
  }, [noteRead, onOperationFailure]);

  /**
   * Replaces the window instead of extending it, because a jump is "show me that part of the chain", not
   * "continue from here". The cursor stays a cursor: the tail reads the page ending at the seq, the head the
   * page whose aligned start holds it, so both keep their hashes-anchored verdict for exactly the rows shown.
   */
  const jump = useCallback(async () => {
    if (jumpSeq === null || jumpSeq < 1 || pageInFlight.current) {
      return;
    }
    // Captured before the request: a read landing while the jump is in flight must not change what "back"
    // returns to, and a refused jump must leave the previous window as it was.
    const previous: WindowSnapshot | null =
      entries === null
        ? null
        : {
            mode,
            entries,
            intact,
            brokenAtSeq,
            hasOlder,
            possiblyMore,
            unread,
            tailAnchor,
            headStart,
          };
    pageInFlight.current = true;
    setLoading(true);
    try {
      if (mode === 'tail') {
        const answer = await readAuditTail(jumpSeq + 1, PAGE);
        if (isFailure(answer)) {
          noteRead('window', answer);
        } else {
          setEntries(answer.entries);
          setIntact(answer.intact);
          setBrokenAtSeq(answer.brokenAtSeq);
          setHasOlder(answer.hasOlder);
          setTailAnchor(jumpSeq + 1);
          setBeforeJump(previous);
          noteRead('window', null);
        }
        return;
      }
      const start = Math.floor((jumpSeq - 1) / PAGE) * PAGE;
      const answer = await readAuditPage(start, PAGE);
      if (isFailure(answer)) {
        noteRead('window', answer);
      } else {
        setEntries(answer.entries);
        setIntact(answer.intact);
        setBrokenAtSeq(answer.brokenAtSeq);
        setPossiblyMore(answer.possiblyMore);
        setHeadStart(start);
        setBeforeJump(previous);
        noteRead('window', null);
      }
    } finally {
      pageInFlight.current = false;
      setLoading(false);
    }
  }, [
    brokenAtSeq,
    entries,
    hasOlder,
    headStart,
    intact,
    jumpSeq,
    mode,
    noteRead,
    possiblyMore,
    tailAnchor,
    unread,
  ]);

  const restore = useCallback(() => {
    if (beforeJump === null) {
      return;
    }
    setEntries(beforeJump.entries);
    setIntact(beforeJump.intact);
    setBrokenAtSeq(beforeJump.brokenAtSeq);
    setHasOlder(beforeJump.hasOlder);
    setPossiblyMore(beforeJump.possiblyMore);
    setUnread(beforeJump.unread);
    setTailAnchor(beforeJump.tailAnchor);
    setHeadStart(beforeJump.headStart);
    setBeforeJump(null);
  }, [beforeJump]);

  const segments = segmentReading(entries, mode, health, tailAnchor === null);
  const anchorReading = anchorVerdictReading(health);
  const jumped = mode === 'tail' ? tailAnchor !== null : headStart > 0;
  const emptyText = unread
    ? t('chain.unread')
    : jumped
      ? t('chain.jumpEmpty')
      : mode === 'head'
        ? t('chain.headEmpty')
        : t('chain.empty');

  const columns: TableProps<AuditEntry>['columns'] = useMemo(
    () => [
      { title: t('chain.seq'), dataIndex: 'seq', key: 'seq', width: 60 },
      {
        title: t('chain.occurredAt'),
        dataIndex: 'occurredAtEpochMillis',
        key: 'occurredAt',
        render: when,
        width: 170,
      },
      // One line each, clipped by the browser rather than by a slice: a UUID in a narrow column wrapped over five
      // lines in a real viewport, which made every row a paragraph and the table unreadable. The full value is
      // still in the DOM, and the expanded row carries it whole. Every column is given a width and the table is
      // allowed to scroll, because leaving one column unspecified handed the leftover 158px to the detail - the
      // only column written to be read - while the identifiers kept their full share.
      {
        title: t('chain.actor'),
        dataIndex: 'actor',
        key: 'actor',
        width: 150,
        // The badge only says where the handle came from; the handle itself always goes through ActorName,
        // so a long mcp: principal collapses like any other instead of printing its tail.
        render: (value: string) => (
          <Space size={4}>
            {value.startsWith('mcp:') ? <Tag color="purple">MCP</Tag> : null}
            <ActorName actor={value} />
          </Space>
        ),
      },
      {
        title: t('chain.action'),
        dataIndex: 'action',
        key: 'action',
        width: 150,
        render: (value: string) => actionLabel(value),
      },
      {
        title: t('chain.target'),
        dataIndex: 'target',
        key: 'target',
        width: 170,
        render: (value: string) =>
          value.length > 0 ? (
            <Typography.Text code ellipsis>
              {value}
            </Typography.Text>
          ) : (
            '—'
          ),
      },
      {
        title: t('common.detail'),
        dataIndex: 'detail',
        key: 'detail',
        width: 300,
        render: (value: string) =>
          value.length > 0 ? <Typography.Text ellipsis>{value}</Typography.Text> : '—',
      },
      {
        title: t('chain.hash'),
        dataIndex: 'hash',
        key: 'hash',
        width: 120,
        // Present, not decorative: this column is why a reader does not have to trust this server. Pinned on the
        // right because the table is wider than the console and a scroll nobody can see is a column that is not
        // there - measured in a 1440 viewport, where the unpinning left it off screen.
        fixed: 'right',
        render: (value: string) => (
          <Typography.Text code ellipsis>
            {value}
          </Typography.Text>
        ),
      },
    ],
    [t, when, actionLabel],
  );

  return (
    <Card
      title={t('chain.title')}
      extra={
        <Space size={8} wrap>
          <Segmented
            size="small"
            value={mode}
            onChange={(value) => {
              setEntries(null);
              setUnread(false);
              setTailAnchor(null);
              setHeadStart(0);
              setMode(value as ChainMode);
            }}
            options={[
              { label: t('chain.mode.tail'), value: 'tail' },
              { label: t('chain.mode.head'), value: 'head' },
            ]}
          />
          <ReadStamp lastReadAt={lastReadAt} stale={stale} />
          {mode === 'tail' && hasOlder ? (
            <Button
              size="small"
              icon={<HistoryOutlined />}
              loading={loading}
              onClick={() => void loadOlder()}
            >
              {t('chain.older')}
            </Button>
          ) : null}
          {mode === 'head' && possiblyMore ? (
            <Button
              size="small"
              icon={<HistoryOutlined />}
              loading={loading}
              onClick={() => void loadNext()}
            >
              {t('chain.headNext')}
            </Button>
          ) : null}
          <Space.Compact size="small">
            <InputNumber
              size="small"
              min={1}
              precision={0}
              value={jumpSeq}
              aria-label={t('chain.jumpPlaceholder')}
              placeholder={t('chain.jumpPlaceholder')}
              onChange={(value) => setJumpSeq(typeof value === 'number' ? value : null)}
              onPressEnter={() => void jump()}
              style={{ width: 112 }}
            />
            <Button size="small" loading={loading} onClick={() => void jump()}>
              {t('chain.jump')}
            </Button>
          </Space.Compact>
          {beforeJump !== null && beforeJump.mode === mode ? (
            <Button size="small" icon={<RollbackOutlined />} disabled={loading} onClick={restore}>
              {t('chain.back')}
            </Button>
          ) : null}
          <Button
            size="small"
            icon={<ReloadOutlined />}
            loading={loading}
            onClick={() => void refresh()}
          >
            {t('common.refresh')}
          </Button>
        </Space>
      }
    >
      <InlineFailures
        failures={[readFailures.window, readFailures.health]}
        onRetry={() => void refresh()}
      />
      <Space size={8} wrap style={{ marginBottom: 'var(--lp-space-3)' }}>
        {intact ? (
          <Tag color="green">{t('chain.pageIntact')}</Tag>
        ) : (
          <Tag color="red" icon={<SafetyCertificateOutlined />}>
            {t('chain.brokenAt', { seq: brokenAtSeq ?? '' })}
          </Tag>
        )}
        {segments === null ? null : <Tag>{segmentLabel(segments)}</Tag>}
        {health === null ? (
          <Typography.Text type="secondary">{t('chain.healthLoading')}</Typography.Text>
        ) : (
          <>
            <Typography.Text type="secondary">
              {t('chain.health', {
                events: health.events,
                verdict: health.intact
                  ? t(health.complete ? 'chain.allWalked' : 'chain.stoppedAtLimit')
                  : '',
                broken:
                  health.brokenAtSeq !== null
                    ? t('chain.brokenClause', { seq: health.brokenAtSeq })
                    : '',
              })}
            </Typography.Text>
            <Typography.Text type="secondary">{anchorReading}</Typography.Text>
          </>
        )}
      </Space>
      <Typography.Paragraph type="secondary" style={{ marginTop: 'var(--lp-space-0)' }}>
        {t(mode === 'head' ? 'chain.headExplainer' : 'chain.coverage')}
      </Typography.Paragraph>
      <ReadableTable
        tableId="audit-chain"
        rowKey="seq"
        size="small"
        pagination={false}
        tableLayout="fixed"
        scroll={{ x: 1100 }}
        columns={columns}
        loading={loading}
        reading={entries}
        emptyText={<Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={emptyText} />}
        expandable={{
          expandedRowRender: (row) => (
            <Descriptions column={1} size="small">
              <Descriptions.Item label={t('chain.eventId')}>
                <IdentifierText id={row.id} copyable />
              </Descriptions.Item>
              <Descriptions.Item label={t('common.detail')}>
                <Typography.Paragraph
                  style={{ marginBottom: 'var(--lp-space-0)', whiteSpace: 'pre-wrap' }}
                >
                  {row.detail.length > 0 ? row.detail : t('common.empty')}
                </Typography.Paragraph>
              </Descriptions.Item>
              <Descriptions.Item label={t('chain.rowHash')}>
                <Typography.Text code copyable>
                  {row.hash}
                </Typography.Text>
              </Descriptions.Item>
              <Descriptions.Item label={t('chain.prevHash')}>
                <Typography.Text code copyable>
                  {row.prevHash}
                </Typography.Text>
              </Descriptions.Item>
            </Descriptions>
          ),
        }}
      />
    </Card>
  );
}
