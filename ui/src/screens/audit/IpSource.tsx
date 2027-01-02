// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Space, Tag, Typography } from 'antd';
import type { AuditEntry } from '../../api/api';
import { t } from '../../i18n/i18n';

/**
 * The display text for one recorded source address: "本地" for loopback, "内网" for private ranges,
 * "未知" when a public address matched no dataset row, and the dataset's place label otherwise. The
 * server decides the scope; the words are the console's.
 */
export function locationLabel(
  entry: Pick<AuditEntry, 'sourceIp' | 'ipScope' | 'ipLocation'>,
): string {
  if (!entry.sourceIp) {
    return t('audit.ip.none');
  }
  if (entry.ipScope === 'LOCAL') {
    return t('audit.ip.local');
  }
  if (entry.ipScope === 'PRIVATE') {
    return t('audit.ip.private');
  }
  const location = entry.ipLocation?.trim();
  return location ? location : t('audit.ip.unknown');
}

/** IP and its place on one line, the IP in code type so it stays copyable. */
export function IpSourceCell({ entry }: { entry: AuditEntry }) {
  if (!entry.sourceIp) {
    return <Typography.Text type="secondary">{t('audit.ip.none')}</Typography.Text>;
  }
  const scope = entry.ipScope;
  const location = entry.ipLocation?.trim();
  const tone = scope === 'LOCAL' || scope === 'PRIVATE' ? 'blue' : location ? 'green' : 'default';
  return (
    <Space size={6} wrap>
      <Typography.Text code>{entry.sourceIp}</Typography.Text>
      <Tag color={tone}>{locationLabel(entry)}</Tag>
    </Space>
  );
}
