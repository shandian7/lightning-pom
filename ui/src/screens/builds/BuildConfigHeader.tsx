// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ArrowLeftOutlined } from '@ant-design/icons';
import { Button, Flex, Space, Tag, Typography } from 'antd';
import { repositoryUrl, type BuildConfigView, type BuildRepositoryView } from '../../api/api';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';

/** Title, back control and metadata of one build configuration. */
export function BuildConfigHeader(props: {
  config: BuildConfigView | null;
  repository: BuildRepositoryView | undefined;
  onBack: () => void;
}) {
  const { config, repository, onBack } = props;
  return (
    <div className="lp-detail-head">
      <Button type="text" className="lp-detail-back" icon={<ArrowLeftOutlined />} onClick={onBack}>
        {t('builds.detail.back')}
      </Button>
      {config !== null ? (
        <Flex vertical gap={4}>
          <Typography.Title level={2} className="lp-detail-title">
            {config.name}
          </Typography.Title>
          <Space size={10} wrap className="lp-detail-meta">
            <Tag>{config.type}</Tag>
            <Typography.Text type="secondary">
              {repository === undefined ? '—' : repositoryUrl(repository)}
            </Typography.Text>
            <Typography.Text type="secondary">
              {t('builds.configs.branch')}: {config.branch}
            </Typography.Text>
            <Typography.Text type="secondary">
              {t('builds.configs.updatedAt')}: {when(config.updatedAtEpochMillis)}
            </Typography.Text>
          </Space>
        </Flex>
      ) : null}
    </div>
  );
}
