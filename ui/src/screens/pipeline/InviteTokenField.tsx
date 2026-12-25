// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Input } from 'antd';
import { t } from '../../i18n/i18n';

/** The invite-code field and preview action shared by the grant and template-share accept dialogs. */
export function InviteTokenField(props: {
  id: string;
  token: string;
  onToken: (value: string) => void;
  onPreview: () => void;
  busy: boolean;
}) {
  return (
    <>
      <label htmlFor={props.id}>
        {t('pipelines.invite.token')}
        <Input
          id={props.id}
          value={props.token}
          onChange={(event) => props.onToken(event.target.value)}
          placeholder={t('pipelines.invite.token')}
          aria-label={t('pipelines.invite.token')}
        />
      </label>
      <Button
        onClick={props.onPreview}
        loading={props.busy}
        disabled={props.token.trim().length === 0}
      >
        {t('pipelines.invite.preview')}
      </Button>
    </>
  );
}
