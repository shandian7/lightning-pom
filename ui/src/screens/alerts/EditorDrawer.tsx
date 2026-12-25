// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Drawer, Space } from 'antd';
import type { ReactNode } from 'react';
import type { Failure } from '../../api/api';
import { LocalWriteFailure } from '../../components/LocalWriteFailure';
import { t } from '../../i18n/i18n';

/** The shared drawer shell of the alert editors: cancel/save actions and the local write failure slot. */
export function EditorDrawer(props: {
  title: string;
  open: boolean;
  busy: boolean;
  onClose: () => void;
  onSubmit: () => void;
  failure: Failure | null;
  onClear: () => void;
  children: ReactNode;
}) {
  return (
    <Drawer
      title={props.title}
      size={520}
      open={props.open}
      onClose={props.onClose}
      extra={
        <Space>
          <Button onClick={props.onClose}>{t('common.cancel')}</Button>
          <Button type="primary" loading={props.busy} onClick={props.onSubmit}>
            {t('alerts.save')}
          </Button>
        </Space>
      }
    >
      <LocalWriteFailure failure={props.failure} onClose={props.onClear} />
      {props.children}
    </Drawer>
  );
}
