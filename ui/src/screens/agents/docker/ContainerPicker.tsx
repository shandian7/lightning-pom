// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Typography } from 'antd';
import { ContainerSelect } from '../../../components/selectors/domainSelectors';
import { t } from '../../../i18n/i18n';

/** The container selector shared by the docker log and exec panes. */
export function ContainerPicker(props: {
  agentId: string;
  value: string;
  onChange: (value: string) => void;
  disabled?: boolean;
}) {
  return (
    <>
      <Typography.Text>{t('docker.logs.container')}</Typography.Text>
      <ContainerSelect
        agentId={props.agentId}
        ariaLabel={t('docker.logs.container')}
        placeholder={t('docker.logs.containerPlaceholder')}
        value={props.value === '' ? undefined : props.value}
        onChange={(next) => props.onChange(String(next ?? ''))}
        allowClear
        style={{ width: 280 }}
        disabled={props.disabled}
      />
    </>
  );
}
