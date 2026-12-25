// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Modal, Space, Typography } from 'antd';
import { useState } from 'react';
import { isFailure } from '../../api/api';
import {
  previewCrossTenantInvite,
  redeemCrossTenantInvite,
  type InvitePreviewView,
} from '../../api/crossTenantInvites';
import { useReporter } from '../../components/FailureReporter';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { EntitySelect } from '../../components/selectors/EntitySelect';
import { t } from '../../i18n/i18n';
import { definitionFetcher, offeredSideKey } from './grantInviteShared';
import { InviteTokenField } from './InviteTokenField';
import { asInviteFailure } from './PipelineTemplateShares';

/** Paste a grant invite, preview the pairing, then pick this tenant's own definition on the opposite side. */
export function AcceptGrantInviteModal(props: { onClose: () => void; onDone: () => void }) {
  const write = useLocalWriteFailure(useReporter(), 'pipeline-grants-accept');
  const [token, setToken] = useState('');
  const [preview, setPreview] = useState<InvitePreviewView | null>(null);
  const [localDefinitionId, setLocalDefinitionId] = useState('');
  const [accepted, setAccepted] = useState(false);
  const [busy, setBusy] = useState(false);

  const runPreview = async () => {
    write.clear();
    setPreview(null);
    setLocalDefinitionId('');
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
    const answer = await redeemCrossTenantInvite({
      token: token.trim(),
      localDefinitionId: localDefinitionId === '' ? undefined : localDefinitionId,
    });
    setBusy(false);
    const failure = asInviteFailure(answer);
    if (failure !== null) {
      write.note(failure);
      return;
    }
    write.note(null);
    setAccepted(true);
  };

  // Whatever side the issuer offered, ours is the mirror of it - an upstream offer is answered downstream.
  const localLabel =
    preview?.remoteSide === 'DOWNSTREAM'
      ? t('pipelines.grants.accept.localUpstream')
      : t('pipelines.grants.accept.localDownstream');

  return (
    <Modal
      title={t('pipelines.grants.accept.title')}
      open
      onOk={() => (accepted ? props.onClose() : void redeem())}
      onCancel={props.onClose}
      confirmLoading={busy}
      okButtonProps={{
        disabled: preview === null || localDefinitionId === '' || busy || accepted,
      }}
      okText={accepted ? t('pipelines.invite.done') : t('pipelines.grants.accept.confirm')}
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <LocalWriteFailure failure={write.failure} onClose={write.clear} />
        {accepted ? <Alert type="success" title={t('pipelines.grants.accept.success')} /> : null}
        <InviteTokenField
          id="grant-invite-token"
          token={token}
          onToken={(value) => {
            setToken(value);
            setPreview(null);
            setLocalDefinitionId('');
          }}
          onPreview={() => void runPreview()}
          busy={busy}
        />
        {preview === null ? (
          <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
            {t('pipelines.invite.emptyPreview')}
          </Typography.Text>
        ) : (
          <>
            <Space orientation="vertical" size={4}>
              <Typography.Text>
                {t('pipelines.invite.issuer')}：{preview.issuerTenantName}
              </Typography.Text>
              <Typography.Text>
                {t('pipelines.grants.accept.remoteDefinition')}：{preview.remoteResourceName}
              </Typography.Text>
              <Typography.Text>
                {t('pipelines.grants.accept.remoteSide')}：
                {preview.remoteSide === null ? '—' : t(offeredSideKey(preview.remoteSide))}
              </Typography.Text>
              <Typography.Text>
                {t('pipelines.invite.expires')}：
                {new Date(preview.expiresAtEpochMillis).toLocaleString()}
              </Typography.Text>
            </Space>
            <div>
              <Typography.Text>{localLabel}</Typography.Text>
              <EntitySelect
                value={localDefinitionId}
                onChange={(next) => setLocalDefinitionId(next as string)}
                fetch={definitionFetcher}
                placeholder={localLabel}
                ariaLabel={localLabel}
                allowClear
                disabled={preview === null}
                style={{ width: '100%' }}
              />
            </div>
          </>
        )}
      </Space>
    </Modal>
  );
}
