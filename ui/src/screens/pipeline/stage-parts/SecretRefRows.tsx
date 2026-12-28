// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { Button, Input, Select, Space, Typography } from 'antd';
import type { AssetView } from '../../../api/api';
import { t } from '../../../i18n/i18n';

/** A script's secretRefs map an in-script name to one of this tenant's assets - the control plane resolves
 *  the value through `assets.find`. Picking the asset by name replaces a UUID that nobody can read or copy
 *  correctly, and the row shape keeps the free-form reference name next to its fixed target. */
export function SecretRefRows(props: {
  value?: Record<string, string> | undefined;
  onChange: (value: Record<string, string>) => void;
  assets: AssetView[];
}) {
  const entries = Object.entries(props.value ?? {});
  const update = (next: Array<[string, string]>) => {
    props.onChange(Object.fromEntries(next.filter(([name]) => name.length > 0)));
  };
  return (
    <Space orientation="vertical" style={{ width: '100%' }}>
      <Typography.Text>{t('pipelines.secretRefs')}</Typography.Text>
      {entries.map(([name, assetId], rowIndex) => (
        // biome-ignore lint/suspicious/noArrayIndexKey: rows are fully controlled while editing and a row's identity is its position until the set is saved.
        <Space key={`${name}-${rowIndex}`} wrap style={{ width: '100%' }}>
          <Input
            aria-label={t('pipelines.secretRefs.key')}
            style={{ width: 180 }}
            value={name}
            onChange={(event) =>
              update(
                entries.map(([key, value], i) =>
                  i === rowIndex ? [event.target.value, value] : [key, value],
                ),
              )
            }
          />
          <Select
            aria-label={t('pipelines.secretRefs.asset')}
            style={{ minWidth: 240 }}
            showSearch
            popupMatchSelectWidth={false}
            value={assetId}
            options={props.assets.map((asset) => ({
              value: asset.id,
              label: `${asset.name} (${asset.host})`,
            }))}
            onChange={(next) =>
              update(
                entries.map(([key, value], i) => (i === rowIndex ? [key, next] : [key, value])),
              )
            }
          />
          <Button
            danger
            aria-label={t('common.delete')}
            icon={<DeleteOutlined />}
            onClick={() => update(entries.filter((_, i) => i !== rowIndex))}
          />
        </Space>
      ))}
      <Button size="small" icon={<PlusOutlined />} onClick={() => update([...entries, ['', '']])}>
        {t('pipelines.secretRefs.add')}
      </Button>
    </Space>
  );
}
