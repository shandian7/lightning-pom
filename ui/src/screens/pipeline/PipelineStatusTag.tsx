// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Tag } from 'antd';
import type { PipelineRunStatus } from '../../api/api';
import { t } from '../../i18n/i18n';
import { runStatusKey, statusColor } from './i18n/labels';

export function PipelineStatusTag({ status }: { status: PipelineRunStatus }) {
  return <Tag color={statusColor(status)}>{t(runStatusKey(status))}</Tag>;
}
