import {
  AlertOutlined,
  ApartmentOutlined,
  BuildOutlined,
  CloudServerOutlined,
  ClusterOutlined,
  CodeOutlined,
  DatabaseOutlined,
  HomeOutlined,
  ProfileOutlined,
  NodeIndexOutlined,
  SettingOutlined,
  UserOutlined,
} from '@ant-design/icons';
import { Menu } from 'antd';
import { useEffect, useRef } from 'react';
import { localeTag, t } from '../i18n/i18n';
import type { Tab } from '../tabs';

/**
 * The work console's navigation list, deliberately without the Sider that used to host it: the console
 * renders this same list inside its Sider on wide screens and inside a Drawer below 768px, so the menu
 * stays a pure list of the screens and the labels stay in the catalogue. It reports only which screen the
 * operator picked; writing the fragment and dropping the old screen's alerts is the shell's job.
 */
export function ConsoleMenu(props: {
  selected: Tab;
  onSelect: (next: Tab) => void;
  visible?: (tab: Tab) => boolean;
}) {
  const visible = props.visible ?? (() => true);
  const navRef = useRef<HTMLElement>(null);

  // rc-menu draws items as bare list items and forwards no aria-current; the marker that makes a screen
  // reader announce "current page" instead of merely "selected" is mirrored onto the item itself here.
  // The attribute is foreign to React's bookkeeping, so re-renders leave it alone; the effect re-runs on
  // a tab change and on a locale change (a language switch swaps the labels the items render).
  const locale = localeTag();
  useEffect(() => {
    const nav = navRef.current;
    if (!nav) {
      return;
    }
    for (const item of nav.querySelectorAll('li.ant-menu-item')) {
      if (item.classList.contains('ant-menu-item-selected')) {
        item.setAttribute('aria-current', 'page');
      } else {
        item.removeAttribute('aria-current');
      }
    }
  }, [props.selected, locale]);

  return (
    <nav ref={navRef} className="lp-nav" aria-label={t('nav.label')}>
      <Menu
        theme="light"
        mode="inline"
        selectedKeys={[props.selected]}
        onClick={({ key }) => props.onSelect(key as Tab)}
        items={[
          { key: 'home', label: t('nav.home'), icon: <HomeOutlined /> },
          { key: 'agents', label: t('nav.agents'), icon: <ClusterOutlined /> },
          { key: 'assets', label: t('nav.assets'), icon: <CloudServerOutlined /> },
          { key: 'scripts', label: t('nav.scripts'), icon: <CodeOutlined /> },
          { key: 'builds', label: t('nav.builds'), icon: <BuildOutlined /> },
          { key: 'pipelines', label: t('nav.pipelines'), icon: <NodeIndexOutlined /> },
          { key: 'registries', label: t('nav.registries'), icon: <DatabaseOutlined /> },
          { key: 'alerts', label: t('nav.alerts'), icon: <AlertOutlined /> },
          { key: 'audit', label: t('nav.audit'), icon: <ProfileOutlined /> },
          { key: 'org', label: t('nav.org'), icon: <ApartmentOutlined /> },
          { key: 'system', label: t('nav.system'), icon: <SettingOutlined /> },
          { key: 'me', label: t('nav.me'), icon: <UserOutlined /> },
        ].filter((item) => visible(item.key as Tab))}
      />
    </nav>
  );
}
