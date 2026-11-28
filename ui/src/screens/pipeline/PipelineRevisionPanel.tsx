import { Alert, Button, Card, Popconfirm, Select, Space, Tag, Typography } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  getPipelineRevision,
  isFailure,
  listPipelineRevisions,
  restorePipelineRevision,
  type PipelineRevisionView,
  type PipelineStageWrite,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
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
  report: Reporter;
  onRestored: () => void;
}) {
  const onReadFailure = props.report('pipeline-revisions');
  const onWriteFailure = props.report('pipeline-write');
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
    if (isFailure(answer) || !answer || !Array.isArray(answer.records)) {
      if (answer && isFailure(answer)) onReadFailure(answer);
      setRevisions([]);
    } else {
      const rows = answer.records;
      setRevisions(rows);
      setBaseVersion((current) => current ?? rows[1]?.version ?? rows[0]?.version ?? null);
      setTargetVersion((current) => current ?? rows[0]?.version ?? null);
      onReadFailure(null);
    }
    setLoading(false);
  }, [props.definitionId, onReadFailure]);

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
      if (baseAnswer && isFailure(baseAnswer)) onReadFailure(baseAnswer);
      if (targetAnswer && isFailure(targetAnswer)) onReadFailure(targetAnswer);
    });
    return () => {
      active = false;
    };
  }, [baseVersion, targetVersion, props.definitionId, onReadFailure]);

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
      `Restore revision ${targetVersion}`,
    );
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    props.onRestored();
  };

  return (
    <Card size="small" title={t('pipelines.revisions.title')} loading={loading}>
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        {revisions.length === 0 ? (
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
          <Popconfirm title={t('pipelines.revisions.restore')} onConfirm={() => void restore()}>
            <Button danger disabled={targetVersion === null || busy} loading={busy}>
              {t('pipelines.revisions.restore')}
            </Button>
          </Popconfirm>
        </Space>
        <Space wrap>
          <Typography.Text>{t('pipelines.revisions.changed')}:</Typography.Text>
          {changed.length === 0 ? (
            <Tag>—</Tag>
          ) : (
            changed.map((key) => (
              <Tag key={key} color="blue">
                {key}
              </Tag>
            ))
          )}
        </Space>
        <div className="pipeline-revision-diff">
          <pre>{JSON.stringify(base?.definitionSnapshot ?? null, null, 2)}</pre>
          <pre>{JSON.stringify(target?.definitionSnapshot ?? null, null, 2)}</pre>
        </div>
      </Space>
    </Card>
  );
}
