// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { DownOutlined, LogoutOutlined, SettingOutlined, UserOutlined } from '@ant-design/icons';
import { Button, Dropdown, Tooltip } from 'antd';
import type { Principal } from '../api/api';
import { t } from '../i18n/i18n';

/**
 * The account pinned to the rail's bottom band: who is signed in, and the two personal doors - the account
 * screen and signing out. It reads no data; everything it shows arrived with the session.
 */
export function MeCard(props: {
  who: Principal;
  onSignOut: () => Promise<void>;
  /** The icon tiers drop the name and keep just the mark. */
  compact?: boolean;
}) {
  // The account's own display name, else its login name came with it from the session; the UUID is the
  // last resort and always stays on hover.
  const name = props.who.displayName?.trim() || props.who.id;
  const menu = {
    items: [
      { key: 'me', icon: <SettingOutlined />, label: t('nav.me') },
      { key: 'signout', icon: <LogoutOutlined />, label: t('who.signOut') },
    ],
    onClick: ({ key }: { key: string }) => {
      if (key === 'me') {
        window.location.hash = '#/me';
        return;
      }
      if (key === 'signout') {
        void props.onSignOut();
      }
    },
  };

  if (props.compact) {
    return (
      <Tooltip title={`${t('nav.account')} · ${name}`} placement="right">
        <Dropdown menu={menu} trigger={['click']}>
          <Button
            type="text"
            className="lp-me-trigger lp-me-trigger--icon"
            aria-label={t('nav.account')}
          >
            <UserOutlined />
          </Button>
        </Dropdown>
      </Tooltip>
    );
  }

  return (
    <Dropdown menu={menu} trigger={['click']}>
      {/* The name is in the button's text as well as its label: an aria-label that only said "account"
          would hide from the accessibility tree the very person this door signs out. */}
      <Button type="text" className="lp-me-trigger" aria-label={`${t('nav.account')}: ${name}`}>
        <UserOutlined className="lp-me-mark" />
        <span className="lp-me-id" title={props.who.id}>
          {name}
        </span>
        <DownOutlined className="lp-me-caret" />
      </Button>
    </Dropdown>
  );
}
