// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Button, Space, Typography } from 'antd';
import { useState } from 'react';
import { isFailure, type Failure } from '../../api/api';
import { t } from '../../i18n/i18n';

/**
 * A redeemed invite's view carries its own `kind` discriminator, which is also the marker `isFailure`
 * looks for. The contract's Failure always has a message and the view never does, so that field - not
 * `kind` - is what tells a successful redemption from a refusal here.
 */
export function asInviteFailure(answer: unknown): Failure | null {
  return isFailure(answer) && 'message' in answer ? answer : null;
}

/**
 * The one place a plaintext invite code exists. Both flows show it here exactly once: the create answer is
 * the only copy the server ever returns, so the sentence under it is not decoration - losing the code means
 * minting another one.
 */
export function InviteCodeReveal(props: { token: string; expiresAtEpochMillis: number }) {
  const [copied, setCopied] = useState(false);
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(props.token);
      setCopied(true);
    } catch {
      // A refused clipboard leaves the code selectable on screen and antd's own copy affordance in place.
    }
  };
  return (
    <Space orientation="vertical" size={12} style={{ width: '100%' }}>
      <Alert
        type="warning"
        title={t('pipelines.invite.revealTitle')}
        description={t('pipelines.invite.revealBody')}
      />
      <Typography.Text code copyable={{ text: props.token }}>
        {props.token}
      </Typography.Text>
      <Space>
        <Button onClick={() => void copy()}>
          {copied ? t('pipelines.invite.copied') : t('pipelines.invite.copy')}
        </Button>
        <span>
          {t('pipelines.invite.expires')}：{new Date(props.expiresAtEpochMillis).toLocaleString()}
        </span>
      </Space>
    </Space>
  );
}
