// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, InputNumber, Modal, Radio, Space, Typography } from 'antd';
import { useState } from 'react';
import { isFailure } from '../../api/api';
import {
  createCrossTenantInvite,
  type CrossTenantOfferedSide,
  type InviteCreatedView,
} from '../../api/crossTenantInvites';
import { useReporter } from '../../components/FailureReporter';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { EntitySelect } from '../../components/selectors/EntitySelect';
import { t } from '../../i18n/i18n';
import { definitionFetcher, OFFERED_SIDES, offeredSideKey } from './grantInviteShared';
import { InviteCodeReveal } from './PipelineTemplateShares';

/** Mint a grant invite: this tenant's own definition plus the role it plays in the pair. The counterparty
 *  receives the code and supplies their own matching side. */
export function CreateGrantInviteModal(props: { onClose: () => void; onDone: () => void }) {
  const write = useLocalWriteFailure(useReporter(), 'pipeline-grants-invite');
  const [definitionId, setDefinitionId] = useState('');
  const [offeredSide, setOfferedSide] = useState<CrossTenantOfferedSide>('UPSTREAM');
  const [maxUses, setMaxUses] = useState(1);
  const [expiresInHours, setExpiresInHours] = useState<number | null>(null);
  const [created, setCreated] = useState<InviteCreatedView | null>(null);
  const [busy, setBusy] = useState(false);

  const generate = async () => {
    setBusy(true);
    const answer = await createCrossTenantInvite({
      inviteType: 'GRANT',
      resourceId: definitionId,
      offeredSide,
      maxUses,
      ...(expiresInHours == null
        ? {}
        : { expiresAtEpochMillis: Date.now() + expiresInHours * 60 * 60 * 1000 }),
    });
    setBusy(false);
    if (isFailure(answer)) {
      write.note(answer);
      return;
    }
    write.note(null);
    setCreated(answer);
  };

  if (created !== null) {
    return (
      <Modal
        title={t('pipelines.invite.revealTitle')}
        open
        onOk={props.onClose}
        onCancel={props.onClose}
        okText={t('pipelines.invite.done')}
      >
        <InviteCodeReveal
          token={created.token}
          expiresAtEpochMillis={created.expiresAtEpochMillis}
        />
      </Modal>
    );
  }

  return (
    <Modal
      title={t('pipelines.grants.invite.create')}
      open
      onOk={() => void generate()}
      onCancel={props.onClose}
      confirmLoading={busy}
      okButtonProps={{ disabled: definitionId === '' }}
      okText={t('pipelines.invite.generate')}
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <LocalWriteFailure failure={write.failure} onClose={write.clear} />
        <div>
          <Typography.Text>{t('pipelines.grants.invite.definition')}</Typography.Text>
          <EntitySelect
            value={definitionId}
            onChange={(next) => setDefinitionId(next as string)}
            fetch={definitionFetcher}
            placeholder={t('pipelines.grants.invite.definition')}
            ariaLabel={t('pipelines.grants.invite.definition')}
            allowClear
            style={{ width: '100%' }}
          />
        </div>
        <div>
          <Typography.Text>{t('pipelines.grants.invite.side')}</Typography.Text>
          <Radio.Group
            value={offeredSide}
            onChange={(event) => setOfferedSide(event.target.value as CrossTenantOfferedSide)}
            optionType="button"
            options={OFFERED_SIDES.map((side) => ({
              value: side,
              label: t(offeredSideKey(side)),
            }))}
          />
        </div>
        <InputNumber
          min={1}
          max={999}
          value={maxUses}
          onChange={(value) => setMaxUses(value ?? 1)}
          aria-label={t('pipelines.invite.maxUses')}
          style={{ width: '100%' }}
        />
        <InputNumber
          min={1}
          max={8760}
          value={expiresInHours}
          onChange={(value) => setExpiresInHours(value)}
          placeholder={t('pipelines.grants.expiresInHours')}
          style={{ width: '100%' }}
          aria-label={t('pipelines.grants.expiresInHours')}
        />
        <Alert type="info" title={t('pipelines.grants.invite.hint')} />
      </Space>
    </Modal>
  );
}
