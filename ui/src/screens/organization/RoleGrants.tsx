// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Flex, Space, Tag, Typography } from 'antd';
import type { MenuView, RoleView } from '../../api/api';
import { t } from '../../i18n/i18n';
import { rolePageLabel } from './roleLabels';

/** Expanded row: the pages, buttons, actions and scopes a role grants. */
export function RoleGrants(props: { role: RoleView; menus: MenuView[] }) {
  const byCode = new Map(props.menus.map((menu) => [menu.code, menu]));
  const pages = props.role.menus.filter((code) => byCode.get(code)?.kind === 'PAGE');
  const buttons = props.role.menus.filter((code) => byCode.get(code)?.kind !== 'PAGE');
  return (
    <Flex vertical gap={10}>
      <div>
        <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
          {t('org.roles.menus')}
        </Typography.Text>
        <Space size={[4, 4]} wrap style={{ marginTop: 'var(--lp-space-1)' }}>
          {pages.map((code) => (
            <Tag key={code}>{rolePageLabel(code)}</Tag>
          ))}
          {buttons.map((code) => (
            <Tag key={code} variant="filled">
              {code}
              {byCode.get(code)?.actionCode ? ` → ${byCode.get(code)?.actionCode}` : ''}
            </Tag>
          ))}
        </Space>
      </div>
      <div>
        <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
          {t('org.roles.actions')}
        </Typography.Text>
        <Space size={[4, 4]} wrap style={{ marginTop: 'var(--lp-space-1)' }}>
          {props.role.actions.map((code) => (
            <Tag key={code} variant="filled">
              {code}
            </Tag>
          ))}
        </Space>
      </div>
      <div>
        <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
          {t('org.roles.scopes')}
        </Typography.Text>
        <Space size={[4, 4]} wrap style={{ marginTop: 'var(--lp-space-1)' }}>
          {Object.entries(props.role.scopes).map(([type, scope]) => (
            <Tag key={type}>
              {type} · {scope.kind}
              {scope.ids.length > 0 ? ` (${scope.ids.length})` : ''}
            </Tag>
          ))}
        </Space>
      </div>
    </Flex>
  );
}
