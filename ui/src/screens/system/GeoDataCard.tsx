// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useRef, useState, type ChangeEvent } from 'react';
import { App, Alert, Button, Card, Descriptions, Space, Typography } from 'antd';
import {
  importIpGeo,
  isFailure,
  readIpGeo,
  refreshIpGeo,
  type Failure,
  type IpGeoStatusView,
} from '../../api/api';
import { resolve, t } from '../../i18n/i18n';
import { when } from '../../utils/time';

/**
 * The IP geo dataset panel under System settings. It shows which dataset is loaded and offers the two
 * maintenance ways the requirement names: uploading a CSV text and refreshing from the configured URL.
 * Everything is platform-administrator gated on the server; a refusal is shown in the panel.
 */
function statusSourceLabel(source: string | null): string {
  return source === 'REMOTE' ? t('system.geo.source.REMOTE') : t('system.geo.source.MANUAL');
}

export function GeoDataCard() {
  const { message } = App.useApp();
  const [status, setStatus] = useState<IpGeoStatusView | null>(null);
  const [failure, setFailure] = useState<Failure | null>(null);
  const [busy, setBusy] = useState(false);
  const fileRef = useRef<HTMLInputElement | null>(null);

  const load = useCallback(async () => {
    const result = await readIpGeo();
    if (isFailure(result)) {
      setFailure(result);
      return;
    }
    setFailure(null);
    setStatus(result);
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const onPickFile = async (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    event.target.value = '';
    if (!file) {
      return;
    }
    setBusy(true);
    try {
      const text = await file.text();
      const result = await importIpGeo(file.name, text);
      if (isFailure(result)) {
        setFailure(result);
        return;
      }
      setFailure(null);
      setStatus(result);
      message.success(t('system.geo.importOk', { count: result.rowCount }));
    } finally {
      setBusy(false);
    }
  };

  const onRefresh = async () => {
    setBusy(true);
    try {
      const result = await refreshIpGeo();
      if (isFailure(result)) {
        setFailure(result);
        return;
      }
      setFailure(null);
      setStatus(result);
      message.success(t('system.geo.refreshOk'));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Card
      className="lp-section-gap"
      title={t('system.geo.title')}
      extra={
        <Space>
          <input
            ref={fileRef}
            type="file"
            accept=".csv,.txt,text/csv,text/plain"
            style={{ display: 'none' }}
            onChange={(event) => void onPickFile(event)}
          />
          <Button loading={busy} onClick={() => fileRef.current?.click()}>
            {t('system.geo.upload')}
          </Button>
          <Button
            loading={busy}
            disabled={!status?.autoUpdateConfigured}
            onClick={() => void onRefresh()}
          >
            {t('system.geo.refresh')}
          </Button>
        </Space>
      }
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <Typography.Text type="secondary">{t('system.geo.explainer')}</Typography.Text>
        {failure ? <Alert type="error" showIcon title={resolve(failure.message)} /> : null}
        {status?.revision ? (
          <Descriptions
            size="small"
            column={2}
            items={[
              {
                label: t('system.geo.source'),
                children: statusSourceLabel(status.source),
              },
              { label: t('system.geo.file'), children: status.fileName ?? '—' },
              { label: t('system.geo.rows'), children: status.rowCount },
              { label: t('system.geo.size'), children: status.sizeBytes },
              {
                label: t('system.geo.updatedAt'),
                children: status.updatedAtEpochMillis ? when(status.updatedAtEpochMillis) : '—',
              },
              { label: t('system.geo.updatedBy'), children: status.updatedBy ?? '—' },
              {
                label: t('system.geo.autoUpdate'),
                children: status.autoUpdateConfigured
                  ? t('system.geo.autoConfigured', { url: status.autoUpdateUrl })
                  : t('system.geo.autoUnconfigured'),
              },
            ]}
          />
        ) : (
          <Typography.Text>{t('system.geo.none')}</Typography.Text>
        )}
      </Space>
    </Card>
  );
}
