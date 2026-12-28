// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { Button, Input, Select, Space, Typography } from 'antd';
import type { ReactNode } from 'react';
import type { AssetView } from '../api/api';
import { AssetSelect } from './selectors/domainSelectors';

export interface SecretRefRow {
  /** The name the script uses inside its body, e.g. `token`. */
  name: string;
  /** The tenant asset whose value is resolved at dispatch time. */
  assetId: string;
}

/** A record is what the wire wants; the editor keeps rows so an empty new row can exist before it is named. */
export function recordToSecretRows(value: Record<string, string> | undefined): SecretRefRow[] {
  return Object.entries(value ?? {}).map(([name, assetId]) => ({ name, assetId }));
}

export function secretRowsToRecord(rows: readonly SecretRefRow[]): Record<string, string> {
  const out: Record<string, string> = {};
  for (const row of rows) {
    const name = row.name.trim();
    if (name !== '') {
      out[name] = row.assetId;
    }
  }
  return out;
}

/**
 * A script's secret references map an in-script name to one of this tenant's assets - the control plane
 * resolves the value through `assets.find`. Picking the asset by name replaces a UUID nobody can read
 * or copy correctly, and the row shape keeps the free-form reference name next to its fixed target.
 */
export function SecretRefRows(props: {
  value?: SecretRefRow[] | undefined;
  onChange?: ((value: SecretRefRow[]) => void) | undefined;
  assets?: AssetView[] | undefined;
  disabled?: boolean | undefined;
  labels: {
    title?: string | undefined;
    name: string;
    asset: string;
    add: string;
    remove: string;
  };
}): ReactNode {
  const rows = props.value ?? [];
  const update = (next: SecretRefRow[]) => props.onChange?.(next);
  return (
    <Space orientation="vertical" style={{ width: '100%' }}>
      {props.labels.title ? <Typography.Text>{props.labels.title}</Typography.Text> : null}
      {rows.map((row, rowIndex) => (
        // biome-ignore lint/suspicious/noArrayIndexKey: rows are fully controlled while editing and a row's identity is its position until the set is saved.
        <Space key={`secret-${rowIndex}`} wrap style={{ width: '100%' }}>
          <Input
            aria-label={props.labels.name}
            placeholder="NAME"
            style={{ width: 180 }}
            {...(props.disabled === undefined ? {} : { disabled: props.disabled })}
            value={row.name}
            onChange={(event) =>
              update(
                rows.map((current, index) =>
                  index === rowIndex ? { ...current, name: event.target.value } : current,
                ),
              )
            }
          />
          {props.assets !== undefined ? (
            <Select
              aria-label={props.labels.asset}
              style={{ minWidth: 240 }}
              showSearch
              optionFilterProp="label"
              popupMatchSelectWidth={false}
              {...(props.disabled === undefined ? {} : { disabled: props.disabled })}
              {...(row.assetId === '' ? {} : { value: row.assetId })}
              options={props.assets.map((asset) => ({
                value: asset.id,
                label: `${asset.name} (${asset.host})`,
              }))}
              onChange={(next) =>
                update(
                  rows.map((current, index) =>
                    index === rowIndex ? { ...current, assetId: String(next ?? '') } : current,
                  ),
                )
              }
            />
          ) : (
            <AssetSelect
              ariaLabel={props.labels.asset}
              placeholder={props.labels.asset}
              {...(props.disabled === undefined ? {} : { disabled: props.disabled })}
              value={row.assetId === '' ? undefined : row.assetId}
              onChange={(next) =>
                update(
                  rows.map((current, index) =>
                    index === rowIndex ? { ...current, assetId: String(next ?? '') } : current,
                  ),
                )
              }
            />
          )}
          <Button
            danger
            aria-label={props.labels.remove}
            {...(props.disabled === undefined ? {} : { disabled: props.disabled })}
            icon={<DeleteOutlined />}
            onClick={() => update(rows.filter((_, index) => index !== rowIndex))}
          />
        </Space>
      ))}
      <Button
        size="small"
        {...(props.disabled === undefined ? {} : { disabled: props.disabled })}
        icon={<PlusOutlined />}
        onClick={() => update([...rows, { name: '', assetId: '' }])}
      >
        {props.labels.add}
      </Button>
    </Space>
  );
}
