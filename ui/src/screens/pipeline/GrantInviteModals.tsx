import { Alert, InputNumber, Modal, Radio, Space, Typography } from 'antd';
import { useState } from 'react';
import { isFailure, listPipelines } from '../../api/api';
import {
  createCrossTenantInvite,
  previewCrossTenantInvite,
  redeemCrossTenantInvite,
  type CrossTenantOfferedSide,
  type InviteCreatedView,
  type InvitePreviewView,
} from '../../api/crossTenantInvites';
import { useReporter } from '../../components/FailureReporter';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { EntitySelect, type EntityFetcher } from '../../components/selectors/EntitySelect';
import { t, type MessageKey } from '../../i18n/i18n';
import { InviteTokenField } from './InviteTokenField';
import { asInviteFailure, InviteCodeReveal } from './PipelineTemplateShares';

const OFFERED_SIDES: CrossTenantOfferedSide[] = ['UPSTREAM', 'DOWNSTREAM'];

/** This tenant's own pipeline catalogue, searched by name: the issuer picks one side, never types an id. */
const definitionFetcher: EntityFetcher = async (query, current, size) => {
  const answer = await listPipelines(current, size, query.trim() === '' ? undefined : query.trim());
  if (isFailure(answer)) return answer;
  return {
    ...answer,
    records: answer.records.map((pipeline) => ({
      value: pipeline.id,
      label: `${pipeline.name} · v${pipeline.definitionVersion}`,
    })),
  };
};

function offeredSideKey(side: CrossTenantOfferedSide): MessageKey {
  return side === 'UPSTREAM'
    ? 'pipelines.grants.invite.side.UPSTREAM'
    : 'pipelines.grants.invite.side.DOWNSTREAM';
}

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
      expiresAtEpochMillis:
        expiresInHours == null ? undefined : Date.now() + expiresInHours * 60 * 60 * 1000,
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
