// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Layout, Result, Spin } from 'antd';
import type { Failure } from '../api/api';
import { t } from '../i18n/i18n';
import { FailureAlerts } from './FailureAlerts';

/** Shown while the permission snapshot is still on its way; the console cannot guess a screen list. */
export function ConsolePermissionLoading() {
  return (
    <Layout.Content className="lp-content lp-standby">
      <Spin description={t('permission.loading')} />
    </Layout.Content>
  );
}

/** The read failed: keep the shell, the alerts and the reconnect banner so the reason stays readable. */
export function ConsolePermissionUnavailable(props: {
  failures: Record<string, Failure>;
  reconnecting: boolean;
  onReload: () => void;
}) {
  return (
    <Layout className="lp-console">
      <Layout.Content className="lp-content">
        <div className="lp-page">
          <FailureAlerts failures={props.failures} reconnecting={props.reconnecting} />
          <Result
            status="403"
            title={t('permission.unavailable')}
            extra={
              <Button type="primary" onClick={props.onReload}>
                {t('common.refresh')}
              </Button>
            }
          />
        </div>
      </Layout.Content>
    </Layout>
  );
}
