import { Alert, Button, Modal, Space, Typography } from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  getPipelineLogs,
  isFailure,
  type PipelineLogEntry,
  type PipelineStageView,
} from '../../../api/api';
import type { Reporter } from '../../../components/FailureAlert';
import { InlineFailures } from '../../../components/InlineFailures';
import { escalatedFailure } from '../../../components/failurePolicy';
import { t } from '../../../i18n/i18n';
import { useReadFailure } from '../../../hooks/useReadFailure';

const LOG_PAGE_LIMIT = 200;
const LOG_POLL_MILLIS = 1_500;
const LOG_BURST_PAGES = 5;
const LOG_TAIL_ENTRIES = 2_000;
const LOG_TAIL_BYTES = 512 * 1024;
const logEncoder = new TextEncoder();

type LogReadResult = 'page' | 'caught' | 'done' | 'failed' | 'stale';

function logLine(entry: PipelineLogEntry): string {
  return `[${entry.seq}] ${entry.stream} ${entry.text}`;
}

function logEntryBytes(entry: PipelineLogEntry): number {
  return logEncoder.encode(logLine(entry)).byteLength;
}

export function StageLogModal(props: {
  stage: PipelineStageView;
  /** The definition says this stage is a script, which is a fact about the definition, not a guess from
   *  the config's text: a script's output lives in its own run record, not in this transcript. */
  scriptStage: boolean;
  runId: string;
  onClose: () => void;
  report: Reporter;
}) {
  const [readFailure, setReadFailure] = useReadFailure();
  const [readEpoch, setReadEpoch] = useState(0);
  const [entries, setEntries] = useState<PipelineLogEntry[]>([]);
  const [done, setDone] = useState(false);
  const [truncated, setTruncated] = useState(false);
  const [dropped, setDropped] = useState(0);
  const cursor = useRef(1);
  const lastSeq = useRef(0);
  const entriesRef = useRef<PipelineLogEntry[]>([]);
  const bytes = useRef(0);
  const droppedRef = useRef(0);
  const generation = useRef(0);
  const onFailureRef = useRef(props.report('pipeline-logs'));
  onFailureRef.current = props.report('pipeline-logs');

  const readPage = useCallback(
    async (currentGeneration: number): Promise<LogReadResult> => {
      const answer = await getPipelineLogs(
        props.runId,
        props.stage.stageRunId,
        cursor.current,
        LOG_PAGE_LIMIT,
      );
      if (generation.current !== currentGeneration) {
        return 'stale';
      }
      if (isFailure(answer)) {
        setReadFailure(answer);
        onFailureRef.current(escalatedFailure([answer]));
        return 'failed';
      }
      setReadFailure(null);
      const fresh = answer.entries
        .filter((entry) => entry.seq > lastSeq.current)
        .sort((left, right) => left.seq - right.seq)
        .filter((entry, index, all) => index === 0 || entry.seq !== all[index - 1]?.seq);
      const merged = [...entriesRef.current, ...fresh];
      let mergedBytes = bytes.current;
      for (const entry of fresh) {
        mergedBytes += logEntryBytes(entry);
        lastSeq.current = Math.max(lastSeq.current, entry.seq);
      }
      cursor.current = Math.max(cursor.current, answer.nextSeq, lastSeq.current);
      let removed = 0;
      while (merged.length > LOG_TAIL_ENTRIES || mergedBytes > LOG_TAIL_BYTES) {
        const oldest = merged.shift();
        if (oldest === undefined) {
          break;
        }
        mergedBytes -= logEntryBytes(oldest);
        removed += 1;
      }
      entriesRef.current = merged;
      bytes.current = mergedBytes;
      if (removed > 0) {
        droppedRef.current += removed;
      }
      setEntries(merged);
      setDropped(droppedRef.current);
      setDone(answer.done);
      setTruncated(answer.truncated);
      onFailureRef.current(null);
      if (answer.done) {
        return 'done';
      }
      return answer.entries.length < LOG_PAGE_LIMIT ? 'caught' : 'page';
    },
    [props.runId, props.stage.stageRunId, setReadFailure],
  );

  useEffect(() => {
    const currentGeneration = ++generation.current;
    cursor.current = 1;
    lastSeq.current = 0;
    entriesRef.current = [];
    bytes.current = 0;
    droppedRef.current = 0;
    setEntries([]);
    setDone(false);
    setTruncated(false);
    setDropped(0);

    let cancelled = false;
    let pumping = false;
    let timer: number | null = null;
    const clearTimer = () => {
      if (timer !== null) {
        window.clearTimeout(timer);
        timer = null;
      }
    };
    const schedule = (delay: number) => {
      if (!cancelled) {
        timer = window.setTimeout(() => {
          timer = null;
          void pump();
        }, delay);
      }
    };
    const pump = async () => {
      if (cancelled || pumping || document.visibilityState !== 'visible') {
        return;
      }
      pumping = true;
      try {
        for (let page = 0; page < LOG_BURST_PAGES; page += 1) {
          if (cancelled || document.visibilityState !== 'visible') {
            return;
          }
          const result = await readPage(currentGeneration);
          if (cancelled || result === 'stale' || result === 'done') {
            return;
          }
          if (result === 'failed' || result === 'caught') {
            schedule(LOG_POLL_MILLIS);
            return;
          }
        }
        schedule(0);
      } finally {
        pumping = false;
      }
    };

    const onVisibility = () => {
      if (cancelled) {
        return;
      }
      if (document.visibilityState === 'visible') {
        clearTimer();
        if (!pumping) {
          void pump();
        }
      } else {
        clearTimer();
      }
    };

    document.addEventListener('visibilitychange', onVisibility);
    void pump();
    return () => {
      cancelled = true;
      generation.current += 1;
      clearTimer();
      document.removeEventListener('visibilitychange', onVisibility);
    };
  }, [readPage, props.runId, props.stage.stageRunId, readEpoch]);

  const text = useMemo(() => entries.map(logLine).join('\n'), [entries]);

  const copyLogs = useCallback(async () => {
    try {
      await navigator.clipboard.writeText(text);
    } catch {
      // Clipboard access can be refused; the transcript stays selectable in the pre below.
    }
  }, [text]);

  const downloadLogs = useCallback(() => {
    const blob = new Blob([text], { type: 'text/plain;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const anchor = document.createElement('a');
    anchor.href = url;
    anchor.download = `${props.stage.stageKey}.log`;
    anchor.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 0);
  }, [props.stage.stageKey, text]);

  return (
    <Modal
      title={`${t('pipelines.logs')} · ${props.stage.stageKey}`}
      open
      onCancel={props.onClose}
      footer={<Button onClick={props.onClose}>{t('common.close')}</Button>}
      width={900}
    >
      <InlineFailures failures={[readFailure]} onRetry={() => setReadEpoch((value) => value + 1)} />
      {props.scriptStage ? <Alert type="info" title={t('pipelines.noScriptOutput')} /> : null}
      {truncated ? <Alert type="warning" title={t('common.truncated')} /> : null}
      {dropped > 0 ? (
        <Alert type="warning" title={t('pipelines.logs.tailTruncated', { count: dropped })} />
      ) : null}
      {/* A transcript can be a few thousand lines; an unbounded <pre> pushes the close button off screen
          and makes the page itself the scroll container. The toolbar is what makes a long log usable. */}
      <Space size={8} wrap style={{ marginBottom: 'var(--lp-space-2)' }}>
        <Button size="small" onClick={() => void copyLogs()}>
          {t('common.copy')}
        </Button>
        <Button size="small" onClick={() => downloadLogs()}>
          {t('common.download')}
        </Button>
      </Space>
      <section aria-label={t('pipelines.logs')}>
        <pre style={{ maxHeight: 420, overflow: 'auto', whiteSpace: 'pre-wrap' }}>{text}</pre>
      </section>
      {!done ? <Typography.Text type="secondary">{t('app.loadingScreen')}</Typography.Text> : null}
    </Modal>
  );
}
