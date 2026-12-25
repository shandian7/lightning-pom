// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  HistoryOutlined,
  ReloadOutlined,
  RollbackOutlined,
  SafetyCertificateOutlined,
} from '@ant-design/icons';
import { Button, Card, Empty, InputNumber, Segmented, Space, Tag, Typography } from 'antd';
import { useMemo } from 'react';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { t } from '../../i18n/i18n';
import { ReadStamp } from '../../hooks/useLiveRefresh';
import { ChainRowDetail, chainColumns } from './chainColumns';
import { anchorVerdictReading, segmentLabel, segmentReading, type ChainMode } from './chainReading';
import { useAuditChain } from './useAuditChain';

export function ChainCard() {
  const chain = useAuditChain();
  const {
    mode,
    entries,
    intact,
    brokenAtSeq,
    hasOlder,
    possiblyMore,
    unread,
    health,
    readFailures,
    loading,
    tailAnchor,
    headStart,
    jumpSeq,
    setJumpSeq,
    beforeJump,
    refresh,
    lastReadAt,
    stale,
    loadOlder,
    loadNext,
    jump,
    restore,
    switchMode,
  } = chain;

  const segments = segmentReading(entries, mode, health, tailAnchor === null);
  const anchorReading = anchorVerdictReading(health);
  const jumped = mode === 'tail' ? tailAnchor !== null : headStart > 0;
  const emptyText = unread
    ? t('chain.unread')
    : jumped
      ? t('chain.jumpEmpty')
      : mode === 'head'
        ? t('chain.headEmpty')
        : t('chain.empty');

  const columns = useMemo(() => chainColumns(), [t]);

  return (
    <Card
      title={t('chain.title')}
      extra={
        <Space size={8} wrap>
          <Segmented
            size="small"
            value={mode}
            onChange={(value) => switchMode(value as ChainMode)}
            options={[
              { label: t('chain.mode.tail'), value: 'tail' },
              { label: t('chain.mode.head'), value: 'head' },
            ]}
          />
          <ReadStamp lastReadAt={lastReadAt} stale={stale} />
          {mode === 'tail' && hasOlder ? (
            <Button
              size="small"
              icon={<HistoryOutlined />}
              loading={loading}
              onClick={() => void loadOlder()}
            >
              {t('chain.older')}
            </Button>
          ) : null}
          {mode === 'head' && possiblyMore ? (
            <Button
              size="small"
              icon={<HistoryOutlined />}
              loading={loading}
              onClick={() => void loadNext()}
            >
              {t('chain.headNext')}
            </Button>
          ) : null}
          <Space.Compact size="small">
            <InputNumber
              size="small"
              min={1}
              precision={0}
              value={jumpSeq}
              aria-label={t('chain.jumpPlaceholder')}
              placeholder={t('chain.jumpPlaceholder')}
              onChange={(value) => setJumpSeq(typeof value === 'number' ? value : null)}
              onPressEnter={() => void jump()}
              style={{ width: 112 }}
            />
            <Button size="small" loading={loading} onClick={() => void jump()}>
              {t('chain.jump')}
            </Button>
          </Space.Compact>
          {beforeJump !== null && beforeJump.mode === mode ? (
            <Button size="small" icon={<RollbackOutlined />} disabled={loading} onClick={restore}>
              {t('chain.back')}
            </Button>
          ) : null}
          <Button
            size="small"
            icon={<ReloadOutlined />}
            loading={loading}
            onClick={() => void refresh()}
          >
            {t('common.refresh')}
          </Button>
        </Space>
      }
    >
      <InlineFailures
        failures={[readFailures.window, readFailures.health]}
        onRetry={() => void refresh()}
      />
      <Space size={8} wrap style={{ marginBottom: 'var(--lp-space-3)' }}>
        {intact ? (
          <Tag color="green">{t('chain.pageIntact')}</Tag>
        ) : (
          <Tag color="red" icon={<SafetyCertificateOutlined />}>
            {t('chain.brokenAt', { seq: brokenAtSeq ?? '' })}
          </Tag>
        )}
        {segments === null ? null : <Tag>{segmentLabel(segments)}</Tag>}
        {health === null ? (
          <Typography.Text type="secondary">{t('chain.healthLoading')}</Typography.Text>
        ) : (
          <>
            <Typography.Text type="secondary">
              {t('chain.health', {
                events: health.events,
                verdict: health.intact
                  ? t(health.complete ? 'chain.allWalked' : 'chain.stoppedAtLimit')
                  : '',
                broken:
                  health.brokenAtSeq !== null
                    ? t('chain.brokenClause', { seq: health.brokenAtSeq })
                    : '',
              })}
            </Typography.Text>
            <Typography.Text type="secondary">{anchorReading}</Typography.Text>
          </>
        )}
      </Space>
      <Typography.Paragraph type="secondary" style={{ marginTop: 'var(--lp-space-0)' }}>
        {t(mode === 'head' ? 'chain.headExplainer' : 'chain.coverage')}
      </Typography.Paragraph>
      <ReadableTable
        tableId="audit-chain"
        rowKey="seq"
        size="small"
        pagination={false}
        tableLayout="fixed"
        scroll={{ x: 1100 }}
        columns={columns}
        loading={loading}
        reading={entries}
        emptyText={<Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={emptyText} />}
        expandable={{
          expandedRowRender: (row) => <ChainRowDetail row={row} />,
        }}
      />
    </Card>
  );
}
