// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { LinkOutlined } from '@ant-design/icons';
import { Button, Card, Space, Typography } from 'antd';
import { useEffect, useState } from 'react';
import { beginOidcBind, isFailure, readOidcStatus } from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { t } from '../../i18n/i18n';
import { clearOidcBindMarker, goToIssuer, markOidcBindStarted } from './oidcBindFlow';

/**
 * The explicit binding door in "my account". Like the sign-in card's external button, it is
 * fetched rather than assumed: a deployment without OIDC never shows it. The start is a POST because it
 * changes state - the CSRF handshake rides with it - and the answer is the issuer URL the whole page must
 * navigate to; the flow itself lives in the session, and the callback lands on `/?oidc=bound` or
 * `/?oidc=failed`, which the shell reads.
 */
export function OidcBindCard() {
  const onWrite = useReport('me-oidc-bind');
  const [displayName, setDisplayName] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    let alive = true;
    void readOidcStatus().then((answer) => {
      if (alive && !isFailure(answer) && answer.enabled) {
        setDisplayName(answer.displayName);
      }
    });
    return () => {
      alive = false;
    };
  }, []);

  const onBind = async () => {
    setBusy(true);
    markOidcBindStarted();
    const answer = await beginOidcBind();
    if (isFailure(answer)) {
      clearOidcBindMarker();
      setBusy(false);
      onWrite(answer);
      return;
    }
    onWrite(null);
    goToIssuer(answer.redirectUrl);
  };

  if (displayName === null) {
    return null;
  }

  return (
    <Card
      title={
        <Space size={8}>
          <LinkOutlined />
          {t('me.oidc.title')}
        </Space>
      }
    >
      <Typography.Paragraph type="secondary">
        {t('me.oidc.explainer', { name: displayName })}
      </Typography.Paragraph>
      <Typography.Paragraph type="secondary">{t('me.oidc.privileged')}</Typography.Paragraph>
      <Button type="primary" loading={busy} onClick={() => void onBind()}>
        {t('me.oidc.bind')}
      </Button>
      <Typography.Paragraph
        type="secondary"
        style={{ marginTop: 'var(--lp-space-3)', marginBottom: 'var(--lp-space-0)' }}
      >
        {t('me.oidc.unbindHint')}
      </Typography.Paragraph>
    </Card>
  );
}
