import { Tag } from 'antd';
import type { PipelineRunStatus } from '../../api/api';

const COLORS: Record<PipelineRunStatus, string> = {
  QUEUED: 'default',
  RUNNING: 'processing',
  PAUSED: 'warning',
  CANCELLING: 'warning',
  SUCCEEDED: 'success',
  FAILED: 'error',
  CANCELLED: 'default',
  PARTIAL: 'warning',
  ABNORMAL: 'error',
};

export function PipelineStatusTag({ status }: { status: PipelineRunStatus }) {
  return <Tag color={COLORS[status]}>{status}</Tag>;
}
