// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Button, Descriptions, Drawer, Popconfirm, Space, Tag, Typography } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  cancelBuildRun,
  isFailure,
  viewBuildRun,
  type BuildChunk,
  type BuildConfigView,
  type BuildRunView,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { when } from '../../utils/time';
import { t, type MessageKey } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { LOG_STYLE, RUN_STATUS_COLOR, isRunInFlight } from './constants';
import { ReleaseModal } from './ReleaseModal';
import { useReadFailure } from '../../hooks/useReadFailure';

/** A running build's transcript is re-read this often; a terminal one is not read again. */
const LOG_POLL_MILLIS = 1_500;
/** The transcript keeps a tail window: a long build's DOM and string join grow without bound otherwise. */
const MAX_CHUNKS = 2_000;

/**
 * One run: its state, the facts the history row does not carry, and the transcript.
 *
 * <p>The read is cursor-based - `after` is the last sequence this drawer holds - so a reopened or re-polled
 * drawer appends rather than replays. Polling stops on a terminal status; the instance's transcript is a
 * convenience and a restarted control plane honestly answers an empty one, which the empty line says.
 */
export function RunLogDrawer(props: {
  config: BuildConfigView;
  runId: string;
  onClose: () => void;
  onChanged: () => void;
}) {
  const onReadFailure = useReport('build-log');
  const onCancelFailure = useReport('build-cancel');

  const [readFailure, setReadFailure] = useReadFailure();
  const [run, setRun] = useState<BuildRunView | null>(null);
  const [chunks, setChunks] = useState<BuildChunk[]>([]);
  const [cancelling, setCancelling] = useState(false);
  const [releaseOpen, setReleaseOpen] = useState(false);
  const cursor = useRef(0);
  const reading = useRef(false);
  const queued = useRef(false);
  // The drawer outlives the run it was opened on: RunsPanel keeps it mounted while the operator moves
  // from one history row to another, so the cursor and transcript have to be dropped with the old run.
  const runIdRef = useRef(props.runId);

  const read = useCallback(async (): Promise<void> => {
    if (runIdRef.current !== props.runId) {
      runIdRef.current = props.runId;
      cursor.current = 0;
      setChunks([]);
      setRun(null);
    }
    // One read at a time: a poll and a cancel's immediate re-read sharing one cursor would append the
    // same chunk twice, and the transcript would show it twice. A read that arrives while one is in
    // flight - the common case being a run switch - is queued once, so the late answer for the old run
    // cannot starve the new one.
    if (reading.current) {
      queued.current = true;
      return;
    }
    reading.current = true;
    try {
      const answer = await viewBuildRun(props.config.id, props.runId, cursor.current, 500);
      // A read that was in flight for the previous run must not append to the new run's transcript.
      if (runIdRef.current !== props.runId) {
        return;
      }
      if (isFailure(answer)) {
        setReadFailure(answer);
        onReadFailure(escalatedFailure([answer]));
        return;
      }
      setReadFailure(null);
      onReadFailure(null);
      setRun(answer);
      const fresh = answer.chunks.filter((chunk) => chunk.sequence > cursor.current);
      const last = fresh[fresh.length - 1];
      if (last !== undefined) {
        cursor.current = last.sequence;
        setChunks((held) => {
          const merged = [...held, ...fresh];
          return merged.length > MAX_CHUNKS ? merged.slice(merged.length - MAX_CHUNKS) : merged;
        });
      }
    } finally {
      reading.current = false;
      if (queued.current) {
        queued.current = false;
        void read();
      }
    }
  }, [onReadFailure, props.config.id, props.runId, setReadFailure]);

  useEffect(() => {
    void read();
  }, [read]);

  const inFlight = run !== null && isRunInFlight(run.status);
  useEffect(() => {
    if (!inFlight) {
      return undefined;
    }
    const tick = () => {
      if (document.visibilityState === 'visible') {
        void read();
      }
    };
    const timer = setInterval(tick, LOG_POLL_MILLIS);
    return () => clearInterval(timer);
  }, [inFlight, read]);

  const onCancel = useCallback(async () => {
    setCancelling(true);
    const answer = await cancelBuildRun(props.config.id, props.runId);
    setCancelling(false);
    if (isFailure(answer)) {
      onCancelFailure(answer);
      return;
    }
    onCancelFailure(null);
    void read();
    props.onChanged();
  }, [onCancelFailure, props, read]);

  return (
    <>
      <Drawer
        key={props.runId}
        title={
          run === null
            ? t('builds.run.titleUnknown')
            : t('builds.run.title', { buildNo: run.buildNo, status: run.status })
        }
        open
        size={720}
        onClose={props.onClose}
      >
        <Space orientation="vertical" size={12} style={{ width: '100%' }}>
          <InlineFailures failures={[readFailure]} onRetry={() => void read()} />
          {run === null ? null : (
            <>
              <Descriptions
                column={2}
                size="small"
                bordered
                items={[
                  {
                    label: t('builds.runs.status'),
                    children: (
                      <Tag color={RUN_STATUS_COLOR[run.status]}>
                        {t(`builds.runStatus.${run.status}` as MessageKey)}
                      </Tag>
                    ),
                  },
                  {
                    label: t('builds.run.exit'),
                    children: run.exitCode === null ? '—' : run.exitCode,
                  },
                  {
                    label: t('builds.runs.commit'),
                    children:
                      run.commitSha === null ? (
                        '—'
                      ) : (
                        <Typography.Text code>{run.commitSha}</Typography.Text>
                      ),
                  },
                  { label: t('builds.run.requestedBy'), children: run.requestedBy },
                  {
                    label: t('builds.runs.requestedAt'),
                    children: when(run.requestedAtEpochMillis),
                  },
                  {
                    label: t('builds.run.startedAt'),
                    children:
                      run.startedAtEpochMillis === null ? '—' : when(run.startedAtEpochMillis),
                  },
                  {
                    label: t('builds.run.finishedAt'),
                    children:
                      run.finishedAtEpochMillis === null ? '—' : when(run.finishedAtEpochMillis),
                  },
                  { label: t('builds.run.failure'), children: run.failureReason ?? '—' },
                ]}
              />
              {run.logTruncated ? (
                <Alert type="warning" showIcon title={t('builds.run.truncated')} />
              ) : null}
              <Space>
                {inFlight ? (
                  <Can button="builds.cancel">
                    <Popconfirm
                      title={t('builds.runs.cancelConfirm')}
                      description={t('builds.runs.cancelConfirmBody')}
                      okText={t('builds.runs.cancelConfirmOk')}
                      cancelText={t('common.rethink')}
                      okButtonProps={{ danger: true }}
                      onConfirm={() => void onCancel()}
                    >
                      <Button danger loading={cancelling}>
                        {t('builds.run.cancel')}
                      </Button>
                    </Popconfirm>
                  </Can>
                ) : null}
                {run.status === 'SUCCEEDED' ? (
                  <Can button="builds.run">
                    <Button type="primary" onClick={() => setReleaseOpen(true)}>
                      {t('builds.run.release')}
                    </Button>
                  </Can>
                ) : null}
                {run.status !== 'SUCCEEDED' && !inFlight ? (
                  <Typography.Text type="secondary">
                    {t('builds.run.releaseOnlySucceeded')}
                  </Typography.Text>
                ) : null}
              </Space>
              <Typography.Text type="secondary">{t('builds.run.transcript')}</Typography.Text>
              {chunks.length === 0 ? (
                <Typography.Text type="secondary">{t('builds.run.logEmpty')}</Typography.Text>
              ) : (
                <pre style={LOG_STYLE}>{chunks.map((chunk) => chunk.text).join('')}</pre>
              )}
            </>
          )}
        </Space>
      </Drawer>
      {releaseOpen && run !== null ? (
        <ReleaseModal
          config={props.config}
          run={run}
          onClose={() => setReleaseOpen(false)}
          onDone={props.onChanged}
        />
      ) : null}{' '}
    </>
  );
}
