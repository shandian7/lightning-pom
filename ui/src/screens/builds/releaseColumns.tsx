// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Popconfirm, Space, Typography } from 'antd';
import type { TableProps } from 'antd';
import { EnumTag } from '../../components/EnumTag';
import { IdentifierText } from '../../components/IdentifierText';
import type { BuildReleaseTargetView, BuildReleaseView, BuildRunSummary } from '../../api/api';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';
import { Can } from '../../permissions/PermissionProvider';
import { RELEASE_STATUS_COLOR } from './constants';
import type { ReleasePrefill } from './ReleaseModal';
import type { ReleaseFormRequest } from './useReleasePanel';

export function targetColumns(
  agentName: (id: string) => string,
): TableProps<BuildReleaseTargetView>['columns'] {
  return [
    {
      title: t('builds.release.target'),
      dataIndex: 'agentId',
      key: 'agentId',
      render: (id: string) => agentName(id),
    },
    {
      title: t('builds.release.root'),
      dataIndex: 'rootId',
      key: 'rootId',
      render: (rootId: string) => <IdentifierText id={rootId} copyable />,
    },
    { title: t('builds.release.path'), dataIndex: 'targetPath', key: 'targetPath' },
    {
      title: t('builds.release.status'),
      dataIndex: 'status',
      key: 'status',
      render: (status: BuildReleaseTargetView['status']) => (
        <EnumTag domain="releaseStatus" value={status} color={RELEASE_STATUS_COLOR[status]} />
      ),
    },
    {
      title: t('builds.release.failure'),
      dataIndex: 'failureReason',
      key: 'failureReason',
      render: (reason: string | null) => reason ?? '—',
    },
  ];
}

export function releaseColumns(params: {
  busy: string | null;
  buildNoOf: (runId: string) => number | undefined;
  openSteps: (batch: BuildReleaseView) => void;
  onRollback: (batch: BuildReleaseView) => void;
  onForm: (request: ReleaseFormRequest) => void;
  prefill: (batch: BuildReleaseView, noticeText: string) => ReleasePrefill;
  previousSuccess: (batch: BuildReleaseView) => BuildReleaseView | null;
  submit: (batch: BuildReleaseView, targets: BuildReleaseTargetView[]) => Promise<void>;
  stop: (batch: BuildReleaseView) => Promise<void>;
}): TableProps<BuildReleaseView>['columns'] {
  const { busy, buildNoOf, openSteps, onRollback, onForm, prefill, previousSuccess, submit, stop } =
    params;
  return [
    {
      title: t('builds.history.requestedAt'),
      dataIndex: 'requestedAtEpochMillis',
      key: 'requestedAtEpochMillis',
      width: 170,
      render: (millis: number) => when(millis),
    },
    {
      title: t('builds.history.buildNo'),
      key: 'buildNo',
      width: 100,
      render: (_: unknown, batch: BuildReleaseView) => buildNoOf(batch.runId) ?? '—',
    },
    {
      title: t('builds.release.status'),
      dataIndex: 'status',
      key: 'status',
      width: 110,
      render: (status: BuildReleaseView['status']) => (
        <EnumTag domain="releaseStatus" value={status} />
      ),
    },
    {
      title: t('builds.history.counts'),
      key: 'counts',
      width: 170,
      render: (_: unknown, batch: BuildReleaseView) =>
        t('builds.release.counts', {
          succeeded: batch.succeededCount,
          failed: batch.failedCount,
        }),
    },
    {
      title: t('builds.release.failure'),
      dataIndex: 'failureReason',
      key: 'failureReason',
      width: 150,
      render: (reason: string | null) => reason ?? '—',
    },
    {
      title: t('common.actions'),
      key: 'actions',
      width: 420,
      render: (_: unknown, batch: BuildReleaseView) => {
        const failed = batch.targets.filter((target) => target.status === 'FAILED');
        const previous = previousSuccess(batch);
        return (
          <Space size={4} wrap>
            <Button size="small" onClick={() => openSteps(batch)}>
              {t('builds.history.logs')}
            </Button>
            {batch.status !== 'RUNNING' ? (
              <Can button="builds.rollback">
                <Button size="small" danger onClick={() => onRollback(batch)}>
                  {t('builds.history.undo')}
                </Button>
              </Can>
            ) : null}
            {batch.status === 'RUNNING' ? (
              <Popconfirm
                title={t('builds.history.cancelConfirm')}
                okText={t('builds.history.cancelConfirmOk')}
                cancelText={t('common.rethink')}
                onConfirm={() => void stop(batch)}
              >
                <Button size="small" danger loading={busy === batch.id}>
                  {t('builds.history.cancel')}
                </Button>
              </Popconfirm>
            ) : null}
            {/* A running batch is still writing to its targets; copying it, releasing it again or retrying
              its failed machines would race the run in flight, so those doors close while it runs. */}
            <Button
              size="small"
              disabled={batch.status === 'RUNNING'}
              onClick={() =>
                onForm({
                  run: { id: batch.runId, buildNo: buildNoOf(batch.runId) },
                  initial: prefill(batch, t('builds.history.copyNotice')),
                })
              }
            >
              {t('builds.history.copy')}
            </Button>
            <Popconfirm
              title={t('builds.history.againConfirm', { count: batch.targets.length })}
              okText={t('builds.history.againConfirmOk')}
              cancelText={t('common.rethink')}
              onConfirm={() => void submit(batch, batch.targets)}
            >
              <Button
                size="small"
                loading={busy === batch.id}
                disabled={batch.status === 'RUNNING'}
              >
                {t('builds.history.again')}
              </Button>
            </Popconfirm>
            {failed.length === 0 ? null : (
              <Popconfirm
                title={t('builds.history.retryConfirm', { count: failed.length })}
                okText={t('builds.history.retryConfirmOk')}
                cancelText={t('common.rethink')}
                onConfirm={() => void submit(batch, failed)}
              >
                <Button
                  size="small"
                  loading={busy === batch.id}
                  disabled={batch.status === 'RUNNING'}
                >
                  {t('builds.history.retryFailed')}
                </Button>
              </Popconfirm>
            )}
            <Button
              size="small"
              disabled={previous === null}
              title={previous === null ? t('builds.history.rollbackUnavailable') : undefined}
              onClick={() => {
                if (previous === null) {
                  return;
                }
                onForm({
                  run: {
                    id: previous.runId,
                    buildNo: buildNoOf(previous.runId),
                  },
                  initial: prefill(
                    previous,
                    t('builds.history.rollbackNotice', {
                      buildNo: buildNoOf(previous.runId) ?? previous.runId.slice(0, 8),
                    }),
                  ),
                });
              }}
            >
              {t('builds.history.rollback')}
            </Button>
          </Space>
        );
      },
    },
  ];
}

/** The run picker columns, kept beside the batch columns they mirror. */
export function pickRunColumns(
  onPick: (run: BuildRunSummary) => void,
): TableProps<BuildRunSummary>['columns'] {
  return [
    { title: t('builds.runs.buildNo'), dataIndex: 'buildNo', width: 90 },
    {
      title: t('builds.runs.commit'),
      dataIndex: 'commitSha',
      render: (sha: string | null) =>
        sha === null ? '—' : <Typography.Text code>{sha.slice(0, 10)}</Typography.Text>,
    },
    {
      title: t('builds.runs.requestedAt'),
      dataIndex: 'requestedAtEpochMillis',
      render: (millis: number) => when(millis),
    },
    {
      title: t('common.actions'),
      key: 'pick',
      width: 110,
      render: (_: unknown, run: BuildRunSummary) => (
        <Button size="small" type="primary" onClick={() => onPick(run)}>
          {t('builds.release.pick')}
        </Button>
      ),
    },
  ];
}
