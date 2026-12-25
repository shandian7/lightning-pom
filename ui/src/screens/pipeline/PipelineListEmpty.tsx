// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Space, Typography } from 'antd';
import { t } from '../../i18n/i18n';

/** Empty state distinguishes a filtered list with nothing matching from a tenant with no pipelines. */
export function PipelineListEmpty(props: { name: string; onClear: () => void }) {
  return props.name.trim().length > 0 ? (
    <Space orientation="vertical" size={8}>
      <Typography.Text>{t('pipelines.list.filterEmpty', { name: props.name })}</Typography.Text>
      <Button size="small" onClick={props.onClear}>
        {t('common.clearFilter')}
      </Button>
    </Space>
  ) : (
    <Typography.Text>{t('pipelines.empty')}</Typography.Text>
  );
}
