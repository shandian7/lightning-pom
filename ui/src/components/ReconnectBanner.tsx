// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Typography } from 'antd';
import { t } from '../i18n/i18n';

/**
 * What an operator sees while the control plane is not answering: a wait, not a fault.
 *
 * <p>It exists because the honest reading of "no answer" changed with the upgrade centre. Before it, a
 * control plane that did not answer was a control plane that had failed, and the console said so in red.
 * Now it is also what a restart looks like from the browser - and a restart is the thing an upgrade is
 * supposed to do. The alert it replaces is still the right answer to a request that failed; it is the wrong
 * answer to a platform that is coming back.
 *
 * <p>Deliberately not closable: there is nothing to dismiss. The console stops showing it by recovering,
 * which is also the only thing that ends the wait.
 */
export function ReconnectBanner(props: { reconnecting: boolean }) {
  if (!props.reconnecting) {
    return null;
  }
  return (
    <Alert
      type="info"
      showIcon
      title={t('reconnect.title')}
      description={<Typography.Text type="secondary">{t('reconnect.detail')}</Typography.Text>}
      style={{ marginBottom: 'var(--lp-space-4)' }}
    />
  );
}
