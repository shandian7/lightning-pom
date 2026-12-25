// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Button, Checkbox, Input, Modal, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  isFailure,
  listBuildReleaseRollbacks,
  rollbackBuildRelease,
  type BuildReleaseRollbackView,
  type BuildReleaseView,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { ReadableTable } from '../../components/ReadableTable';
import { when } from '../../utils/time';
import { t, type MessageKey } from '../../i18n/i18n';
import { useReadFailure } from '../../hooks/useReadFailure';

const ROLLBACK_STATUS_COLOR: Record<BuildReleaseRollbackView['status'], string> = {
  RUNNING: 'processing',
  SUCCEEDED: 'success',
  PARTIAL: 'warning',
  FAILED: 'error',
};

/**
 * Takes a terminal release's files back.
 *
 * <p>What an operator is choosing here is file-level, not version-level: the files this release replaced
 * are pushed back from the copies the platform kept, and the files it created are removed. The other
 * "rollback" button in the history drawer ships an older successful run again; the two are deliberately
 * worded differently because they undo different things.
 *
 * <p>The echo is the confirmation. The operator has to type the selected target ids out of the checkbox
 * labels above; neither the placeholder nor a fill-in button echoes the expected string, because a control
 * that can be pasted from is not a confirmation. The control plane refuses anything else: on a screen where
 * machines are small, "take this release back" must not be one click away from "take those three back".
 */
export function RollbackModal(props: {
  release: BuildReleaseView;
  agentName: (id: string) => string;
  onClose: () => void;
  onDone: () => void;
}) {
  const onWriteFailure = useReport('build-release-rollback');
  const onHistoryFailure = useReport('build-release-rollback-history');
  const [selected, setSelected] = useState<string[]>(
    props.release.targets.map((target) => target.id),
  );
  const [echo, setEcho] = useState('');
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [readFailure, setReadFailure] = useReadFailure();
  const [history, setHistory] = useState<BuildReleaseRollbackView[] | null>(null);
  const alive = useRef(true);
  const releaseIdRef = useRef(props.release.id);
  releaseIdRef.current = props.release.id;
  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, []);

  const expected = selected.join(',');
  const ready = selected.length > 0 && echo.trim() === expected;

  const loadHistory = useCallback(async (): Promise<boolean> => {
    const releaseId = props.release.id;
    const answer = await listBuildReleaseRollbacks(releaseId, 1, 20);
    if (!alive.current || releaseIdRef.current !== releaseId) {
      return false;
    }
    if (isFailure(answer)) {
      setReadFailure(answer);
      onHistoryFailure(escalatedFailure([answer]));
      return false;
    }
    setReadFailure(null);
    onHistoryFailure(null);
    setHistory(answer.records);
    return true;
  }, [onHistoryFailure, props.release.id, setReadFailure]);

  useLiveRefresh(loadHistory, {
    subject: props.release.id,
    active: history?.some((row) => row.status === 'RUNNING') === true,
    pollMillis: 2_000,
  });

  const submit = useCallback(async () => {
    if (!ready) {
      return;
    }
    setBusy(true);
    const answer = await rollbackBuildRelease(props.release.id, selected, echo.trim());
    setBusy(false);
    if (isFailure(answer)) {
      onWriteFailure(answer);
      return;
    }
    onWriteFailure(null);
    setNotice(t('builds.rollback.filed'));
    setEcho('');
    await loadHistory();
    props.onDone();
  }, [echo, loadHistory, onWriteFailure, props, ready, selected]);

  const columns: TableProps<BuildReleaseRollbackView>['columns'] = useMemo(
    () => [
      {
        title: t('builds.rollback.requestedAt'),
        dataIndex: 'requestedAtEpochMillis',
        key: 'requestedAt',
        render: (value: string) => when(value),
      },
      {
        title: t('builds.rollback.status'),
        dataIndex: 'status',
        key: 'status',
        render: (status: BuildReleaseRollbackView['status']) => (
          <Tag color={ROLLBACK_STATUS_COLOR[status]}>
            {t(`builds.releaseStatus.${status}` as MessageKey)}
          </Tag>
        ),
      },
      {
        title: t('builds.rollback.counts'),
        key: 'counts',
        render: (_: unknown, row: BuildReleaseRollbackView) =>
          t('builds.rollback.countsValue', {
            succeeded: row.succeededCount,
            failed: row.failedCount,
          }),
      },
      {
        title: t('builds.rollback.finishedAt'),
        dataIndex: 'finishedAtEpochMillis',
        key: 'finishedAt',
        render: (value: string | null) => (value === null ? '—' : when(value)),
      },
    ],
    [t, when, ROLLBACK_STATUS_COLOR],
  );

  return (
    <Modal
      open
      width={760}
      title={t('builds.rollback.title')}
      onCancel={props.onClose}
      footer={
        <Space>
          <Button onClick={props.onClose}>{t('common.close')}</Button>
          <Button
            type="primary"
            danger
            loading={busy}
            disabled={!ready}
            onClick={() => void submit()}
          >
            {t('builds.rollback.submit')}
          </Button>
        </Space>
      }
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <Typography.Text type="secondary">{t('builds.rollback.explainer')}</Typography.Text>
        {notice === null ? null : <Alert type="success" showIcon title={notice} />}
        <Typography.Text strong>{t('builds.rollback.targets')}</Typography.Text>
        <Checkbox.Group
          value={selected}
          onChange={(values) => setSelected(values.map(String))}
          style={{ width: '100%' }}
        >
          <Space orientation="vertical">
            {props.release.targets.map((target) => (
              <Checkbox key={target.id} value={target.id}>
                {props.agentName(target.agentId)} · {target.rootId}:{target.targetPath} ·{' '}
                {t(`builds.releaseStatus.${target.status}` as MessageKey)}
              </Checkbox>
            ))}
          </Space>
        </Checkbox.Group>
        <Typography.Text type="secondary">{t('builds.rollback.echoHint')}</Typography.Text>
        <Input
          value={echo}
          onChange={(event) => setEcho(event.target.value)}
          aria-label={t('builds.rollback.echo')}
        />
        <Typography.Text type="secondary">{t('builds.rollback.history')}</Typography.Text>
        <InlineFailures failures={[readFailure]} onRetry={() => void loadHistory()} />
        <ReadableTable<BuildReleaseRollbackView>
          tableId="build-rollback-history"
          rowKey="id"
          size="small"
          pagination={false}
          columns={columns}
          reading={history ?? null}
          scroll={{ x: 560 }}
          emptyText={t('builds.rollback.noHistory')}
        />
      </Space>
    </Modal>
  );
}
