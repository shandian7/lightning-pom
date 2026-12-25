// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Modal, Space, Typography } from 'antd';
import { useState } from 'react';
import {
  previewCrossTenantInvite,
  redeemCrossTenantInvite,
  type InvitePreviewView,
} from '../../api/crossTenantInvites';
import { isFailure } from '../../api/api';
import { useReporter } from '../../components/FailureReporter';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { t } from '../../i18n/i18n';
import { InviteTokenField } from './InviteTokenField';
import { asInviteFailure } from './inviteReveal';

/** Paste a code, see what accepting it would mean, then confirm. Nothing is typed but the code itself. */
export function AcceptShareInviteModal(props: { onClose: () => void; onDone: () => void }) {
  const write = useLocalWriteFailure(useReporter(), 'pipeline-template-shares-accept');
  const [token, setToken] = useState('');
  const [preview, setPreview] = useState<InvitePreviewView | null>(null);
  const [accepted, setAccepted] = useState(false);
  const [busy, setBusy] = useState(false);

  const runPreview = async () => {
    write.clear();
    setPreview(null);
    setBusy(true);
    const answer = await previewCrossTenantInvite(token.trim());
    setBusy(false);
    if (isFailure(answer)) {
      write.note(answer);
      return;
    }
    write.note(null);
    setPreview(answer);
  };

  const redeem = async () => {
    setBusy(true);
    const answer = await redeemCrossTenantInvite({ token: token.trim() });
    setBusy(false);
    const failure = asInviteFailure(answer);
    if (failure !== null) {
      write.note(failure);
      return;
    }
    write.note(null);
    setAccepted(true);
  };

  return (
    <Modal
      title={t('pipelines.shares.accept.title')}
      open
      onOk={() => (accepted ? props.onClose() : void redeem())}
      onCancel={props.onClose}
      confirmLoading={busy}
      okButtonProps={{ disabled: preview === null || busy || accepted }}
      okText={accepted ? t('pipelines.invite.done') : t('pipelines.shares.accept.confirm')}
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <LocalWriteFailure failure={write.failure} onClose={write.clear} />
        {accepted ? <Alert type="success" title={t('pipelines.shares.accept.success')} /> : null}
        <InviteTokenField
          id="share-invite-token"
          token={token}
          onToken={(value) => {
            setToken(value);
            setPreview(null);
          }}
          onPreview={() => void runPreview()}
          busy={busy}
        />
        {preview === null ? (
          <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
            {t('pipelines.invite.emptyPreview')}
          </Typography.Text>
        ) : (
          <Space orientation="vertical" size={4}>
            <Typography.Text>
              {t('pipelines.invite.issuer')}：{preview.issuerTenantName}
            </Typography.Text>
            <Typography.Text>
              {t('pipelines.shares.accept.template')}：{preview.remoteResourceName}
            </Typography.Text>
            <Typography.Text>
              {t('pipelines.invite.expires')}：
              {new Date(preview.expiresAtEpochMillis).toLocaleString()}
            </Typography.Text>
          </Space>
        )}
      </Space>
    </Modal>
  );
}
