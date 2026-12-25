// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Button, Card, Collapse, Popconfirm, Select, Space, Tag, Typography } from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  getPipelineRevision,
  isFailure,
  listPipelineRevisions,
  restorePipelineRevision,
  type Failure,
  type PipelineRevisionView,
  type PipelineStageWrite,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { diffStageKeys } from './graphModel';

function writableStages(revision: PipelineRevisionView | null): PipelineStageWrite[] {
  return (revision?.definitionSnapshot.stages ?? []).map((stage) => ({
    ...stage,
    ...(stage.orchestration ?? {}),
    config: { ...stage.config },
  }));
}

export function PipelineRevisionPanel(props: {
  definitionId: string;
  definitionVersion: number;
  onRestored: () => void;
}) {
  const onReadFailure = useReport('pipeline-revisions');
  const onWriteFailure = useReport('pipeline-write');
  const [readFailures, setReadFailures] = useState<{
    list?: Failure;
    base?: Failure;
    target?: Failure;
  }>({});
  const readFailuresRef = useRef(readFailures);
  const recordReadFailure = useCallback(
    (key: 'list' | 'base' | 'target', failure: Failure | null) => {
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
  const [readEpoch, setReadEpoch] = useState(0);
  const [revisions, setRevisions] = useState<PipelineRevisionView[]>([]);
  const [baseVersion, setBaseVersion] = useState<number | null>(null);
  const [targetVersion, setTargetVersion] = useState<number | null>(null);
  const [base, setBase] = useState<PipelineRevisionView | null>(null);
  const [target, setTarget] = useState<PipelineRevisionView | null>(null);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listPipelineRevisions(props.definitionId, 1, 50);
    if (isFailure(answer)) {
      recordReadFailure('list', answer);
    } else if (!answer || !Array.isArray(answer.records)) {
      setRevisions([]);
    } else {
      const rows = answer.records;
      setRevisions(rows);
      setBaseVersion((current) => current ?? rows[1]?.version ?? rows[0]?.version ?? null);
      setTargetVersion((current) => current ?? rows[0]?.version ?? null);
      recordReadFailure('list', null);
    }
    setLoading(false);
  }, [props.definitionId, recordReadFailure]);

  useEffect(() => {
    void reload();
  }, [reload]);

  useEffect(() => {
    let active = true;
    void Promise.all([
      baseVersion === null
        ? Promise.resolve(null)
        : getPipelineRevision(props.definitionId, baseVersion),
      targetVersion === null
        ? Promise.resolve(null)
        : getPipelineRevision(props.definitionId, targetVersion),
    ]).then(([baseAnswer, targetAnswer]) => {
      if (!active) return;
      setBase(baseAnswer && !isFailure(baseAnswer) ? baseAnswer : null);
      setTarget(targetAnswer && !isFailure(targetAnswer) ? targetAnswer : null);
      recordReadFailure('base', baseAnswer && isFailure(baseAnswer) ? baseAnswer : null);
      recordReadFailure('target', targetAnswer && isFailure(targetAnswer) ? targetAnswer : null);
    });
    return () => {
      active = false;
    };
  }, [baseVersion, targetVersion, props.definitionId, recordReadFailure, readEpoch]);

  const changed = useMemo(
    () => diffStageKeys(writableStages(base), writableStages(target)),
    [base, target],
  );
  const options = revisions.map((revision) => ({
    value: revision.version,
    label: `v${revision.version}`,
  }));

  const restore = async () => {
    if (targetVersion === null) return;
    setBusy(true);
    const answer = await restorePipelineRevision(
      props.definitionId,
      targetVersion,
      target?.definitionSnapshot.name,
      t('pipelines.revisions.restoreNote', { version: targetVersion }),
    );
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    props.onRestored();
  };

  return (
    <Card size="small" title={t('pipelines.revisions.title')} loading={loading}>
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <InlineFailures
          failures={[readFailures.list, readFailures.base, readFailures.target]}
          onRetry={() => {
            setReadEpoch((value) => value + 1);
            void reload();
          }}
        />
        {revisions.length === 0 && readFailures.list === undefined ? (
          <Alert type="info" showIcon title={t('pipelines.revisions.empty')} />
        ) : null}
        <Space wrap>
          <Select
            aria-label={t('pipelines.revisions.base')}
            placeholder={t('pipelines.revisions.base')}
            value={baseVersion}
            onChange={setBaseVersion}
            options={options}
          />
          <span>→</span>
          <Select
            aria-label={t('pipelines.revisions.target')}
            placeholder={t('pipelines.revisions.target')}
            value={targetVersion}
            onChange={setTargetVersion}
            options={options}
          />
          <Popconfirm
            title={t('pipelines.restoreConfirm', { version: targetVersion ?? '' })}
            description={t('pipelines.restoreBody')}
            okText={t('pipelines.revisions.restore')}
            cancelText={t('common.cancel')}
            okButtonProps={{ danger: true }}
            onConfirm={() => void restore()}
          >
            <Button danger disabled={targetVersion === null || busy} loading={busy}>
              {t('pipelines.revisions.restore')}
            </Button>
          </Popconfirm>
        </Space>
        <Space wrap>
          <Typography.Text>{t('pipelines.revisions.changed')}:</Typography.Text>
          {changed.length === 0 ? (
            <Typography.Text type="secondary">{t('pipelines.revisions.equal')}</Typography.Text>
          ) : (
            changed.map((key) => (
              <Tag key={key} color="blue">
                {key}
              </Tag>
            ))
          )}
        </Space>
        <Collapse
          size="small"
          items={[
            {
              key: 'base',
              label: `${t('pipelines.revisions.base')}${
                baseVersion != null ? ` v${baseVersion}` : ''
              }`,
              children: <pre>{JSON.stringify(base?.definitionSnapshot ?? null, null, 2)}</pre>,
            },
            {
              key: 'target',
              label: `${t('pipelines.revisions.target')}${
                targetVersion != null ? ` v${targetVersion}` : ''
              }`,
              children: <pre>{JSON.stringify(target?.definitionSnapshot ?? null, null, 2)}</pre>,
            },
          ]}
        />
      </Space>
    </Card>
  );
}
