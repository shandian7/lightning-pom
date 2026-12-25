// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ArrowLeftOutlined, ReloadOutlined } from '@ant-design/icons';
import { Button, Popconfirm, Space } from 'antd';
import { useEffect, useRef } from 'react';
import type { PipelineRunView } from '../../../api/api';
import { t } from '../../../i18n/i18n';
import { Can } from '../../../permissions/PermissionProvider';
import { ReadStamp } from '../../../hooks/useLiveRefresh';
import { PipelineStatusTag } from '../PipelineStatusTag';
import { ACTIVE_RUN_STATUSES } from './runModel';

export function RunHeader(props: {
  run: PipelineRunView | null;
  runId: string;
  loading: boolean;
  busy: boolean;
  onBack: () => void;
  onRefresh: () => void;
  onCancel: () => void;
  onRerun: () => void;
  lastReadAt: Date | null;
  stale: boolean;
}) {
  const titleRef = useRef<HTMLHeadingElement>(null);
  const { run } = props;
  const runId = run?.id ?? null;
  useEffect(() => {
    // Polling replaces `run` every few seconds; focusing on every object would steal focus from the
    // cancel/retry controls. The route's run id changes only when a rerun opens a different run.
    if (runId !== null) titleRef.current?.focus({ preventScroll: true });
  }, [runId]);

  const title = `${run?.definitionSnapshot.name ?? props.runId} · #${run?.runNo ?? ''}`;
  return (
    <Space wrap>
      <Button icon={<ArrowLeftOutlined aria-hidden="true" />} onClick={props.onBack}>
        {t('pipelines.title')}
      </Button>
      <h2 className="lp-detail-title" tabIndex={-1} ref={titleRef} aria-label={title}>
        {title}
      </h2>
      {run ? <PipelineStatusTag status={run.status} /> : null}
      <Button icon={<ReloadOutlined />} loading={props.loading} onClick={props.onRefresh} />
      <ReadStamp lastReadAt={props.lastReadAt} stale={props.stale} />
      <Can action="CANCEL_PIPELINES">
        {run && ACTIVE_RUN_STATUSES.includes(run.status) ? (
          <Popconfirm
            title={t('pipelines.cancelConfirm')}
            description={t('pipelines.cancelConfirmBody')}
            okText={t('pipelines.cancelConfirmOk')}
            cancelText={t('common.rethink')}
            okButtonProps={{ danger: true }}
            onConfirm={props.onCancel}
          >
            <Button danger loading={props.busy}>
              {t('pipelines.cancel')}
            </Button>
          </Popconfirm>
        ) : null}
      </Can>
      <Can action="RUN_PIPELINES">
        {run && !ACTIVE_RUN_STATUSES.includes(run.status) && run.status !== 'SUCCEEDED' ? (
          <Button loading={props.busy} onClick={props.onRerun}>
            {t('pipelines.rerun')}
          </Button>
        ) : null}
      </Can>
    </Space>
  );
}
