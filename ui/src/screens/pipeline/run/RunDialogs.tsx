import { Button, Empty, Input, Modal } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  getPipelineManifest,
  isFailure,
  type PipelineArtifactView,
  type PipelineManifestEntry,
} from '../../../api/api';
import { EnumTag } from '../../../components/EnumTag';
import type { Reporter } from '../../../components/FailureAlert';
import { InlineFailures } from '../../../components/InlineFailures';
import { ReadableTable } from '../../../components/ReadableTable';
import { escalatedFailure } from '../../../components/failurePolicy';
import { t } from '../../../i18n/i18n';
import type { ApprovalDecision } from './StagesSection';
import { useReadFailure } from '../../../hooks/useReadFailure';

export function ApprovalDecisionModal(props: {
  decision: ApprovalDecision;
  comment: string;
  busy: boolean;
  onCommentChange: (comment: string) => void;
  onConfirm: () => void;
  onCancel: () => void;
}) {
  const { decision } = props;
  return (
    <Modal
      title={decision.approve ? t('pipelines.approval.approve') : t('pipelines.approval.reject')}
      open
      onOk={props.onConfirm}
      onCancel={props.onCancel}
      confirmLoading={props.busy}
    >
      <Input.TextArea
        value={props.comment}
        onChange={(event) => props.onCommentChange(event.target.value)}
        placeholder={t('pipelines.approval.comment')}
        autoSize={{ minRows: 3, maxRows: 6 }}
      />
    </Modal>
  );
}

export function ManifestModal(props: {
  artifact: PipelineArtifactView;
  runId: string;
  onClose: () => void;
  onDownload: (entry: PipelineManifestEntry) => void;
  report: Reporter;
}) {
  const onReadFailureRef = useRef(props.report('pipeline-manifest'));
  onReadFailureRef.current = props.report('pipeline-manifest');
  const [readFailure, setReadFailure] = useReadFailure();
  const [entries, setEntries] = useState<PipelineManifestEntry[]>([]);
  const [loading, setLoading] = useState(true);
  const load = useCallback(async () => {
    setLoading(true);
    const answer = await getPipelineManifest(props.runId, props.artifact.id, undefined, 200);
    setLoading(false);
    if (isFailure(answer)) {
      setReadFailure(answer);
      onReadFailureRef.current(escalatedFailure([answer]));
      return;
    }
    setReadFailure(null);
    onReadFailureRef.current(null);
    setEntries(answer.entries);
  }, [props.runId, props.artifact.id, setReadFailure]);
  useEffect(() => {
    void load();
  }, [load]);
  return (
    <Modal
      title={t('pipelines.manifest')}
      open
      onCancel={props.onClose}
      footer={<Button onClick={props.onClose}>{t('common.close')}</Button>}
      width={800}
    >
      <InlineFailures failures={[readFailure]} onRetry={() => void load()} />
      <ReadableTable
        tableUi={false}
        rowKey="name"
        loading={loading}
        reading={entries}
        emptyText={<Empty description={t('pipelines.manifest.empty')} />}
        columns={[
          { title: t('common.name'), dataIndex: 'name' },
          {
            title: t('pipelines.field.kindLabel'),
            dataIndex: 'kind',
            render: (kind: string) => <EnumTag domain="artifactKind" value={kind} />,
          },
          { title: t('common.bytes'), dataIndex: 'sizeBytes' },
          {
            title: t('common.actions'),
            render: (_: unknown, row: PipelineManifestEntry) => (
              <Button onClick={() => props.onDownload(row)}>{t('pipelines.download')}</Button>
            ),
          },
        ]}
        pagination={false}
      />
    </Modal>
  );
}
