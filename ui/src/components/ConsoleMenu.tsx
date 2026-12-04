import {
  AlertOutlined,
  ApartmentOutlined,
  BuildOutlined,
  CloudServerOutlined,
  ClusterOutlined,
  CodeOutlined,
  ControlOutlined,
  DashboardOutlined,
  DatabaseOutlined,
  DeploymentUnitOutlined,
  HomeOutlined,
  ProfileOutlined,
  NodeIndexOutlined,
  SettingOutlined,
  ThunderboltOutlined,
  UserOutlined,
} from '@ant-design/icons';
import { Menu, type MenuProps } from 'antd';
import { useLayoutEffect, useRef, type ReactNode } from 'react';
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
  /** The compact rail tier asks the menu to drop its labels until the rail is opened. */
  inlineCollapsed?: boolean;
}) {
  const visible = props.visible ?? (() => true);
  const navRef = useRef<HTMLElement>(null);

  // rc-menu draws items as bare list items and forwards no aria-current; the marker that makes a screen
  // reader announce "current page" instead of merely "selected" is mirrored onto the item itself here.
  // The attribute is foreign to React's bookkeeping, so re-renders leave it alone; the effect re-runs on
  // a tab change and on a locale change (a language switch swaps the labels the items render).
  const locale = localeTag();

  // The screens cluster by the job they serve: what has to be watched, what gets built and shipped, and
  // what runs the platform itself. Home stands alone above the three - it is the landing screen, not a
  // peer of any group - and every screen including upgrades is reachable here, so no feature lives only
  // in the header.
  type NavLeaf = { key: Tab; label: string; icon: ReactNode };
  type NavEntry = NavLeaf | { type: 'group'; label: ReactNode; children: NavLeaf[] };

  /** Each grouping carries its own mark: the group heads are scanned before the items under them. */
  const groupLabel = (text: string, icon: ReactNode) => (
    <span className="lp-nav-group">
      {icon}
      {text}
    </span>
  );

  const items: NavEntry[] = [
    { key: 'home', label: t('nav.home'), icon: <HomeOutlined /> },
    {
      type: 'group',
      label: groupLabel(t('nav.group.ops'), <DashboardOutlined aria-hidden="true" />),
      children: [
        { key: 'agents', label: t('nav.agents'), icon: <ClusterOutlined /> },
        { key: 'assets', label: t('nav.assets'), icon: <CloudServerOutlined /> },
        { key: 'alerts', label: t('nav.alerts'), icon: <AlertOutlined /> },
      ],
    },
    {
      type: 'group',
      label: groupLabel(t('nav.group.delivery'), <DeploymentUnitOutlined aria-hidden="true" />),
      children: [
        { key: 'scripts', label: t('nav.scripts'), icon: <CodeOutlined /> },
        { key: 'builds', label: t('nav.builds'), icon: <BuildOutlined /> },
        { key: 'pipelines', label: t('nav.pipelines'), icon: <NodeIndexOutlined /> },
        { key: 'registries', label: t('nav.registries'), icon: <DatabaseOutlined /> },
      ],
    },
    {
      type: 'group',
      label: groupLabel(t('nav.group.platform'), <ControlOutlined aria-hidden="true" />),
      children: [
        { key: 'audit', label: t('nav.audit'), icon: <ProfileOutlined /> },
        { key: 'org', label: t('nav.org'), icon: <ApartmentOutlined /> },
        { key: 'system', label: t('nav.system'), icon: <SettingOutlined /> },
        { key: 'upgrades', label: t('nav.upgrades'), icon: <ThunderboltOutlined /> },
        { key: 'me', label: t('nav.me'), icon: <UserOutlined /> },
      ],
    },
  ];

  /** Drop the screens this session may not open; a group that emptied out goes with them. */
  const filterVisible = (entry: NavEntry): NavEntry | null => {
    if ('type' in entry) {
      const children = entry.children.filter((child) => visible(child.key));
      return children.length > 0 ? { ...entry, children } : null;
    }
    return visible(entry.key) ? entry : null;
  };

  // Layout effect, not effect: the attribute is painted with the render that changed it, so a language
  // switch never shows one frame of "selected" without its current-page marker.
  useLayoutEffect(() => {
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
        // `light` on purpose: the nav paints every colour from --lp-* variables in styles.css, so rc-menu's
        // own theme only supplies structure. Following the console theme here would risk a second paint.
        theme="light"
        mode="inline"
        inlineCollapsed={props.inlineCollapsed}
        selectedKeys={[props.selected]}
        onClick={({ key }) => props.onSelect(key as Tab)}
        items={
          items.map(filterVisible).filter((item): item is NavEntry => item !== null) as NonNullable<
            MenuProps['items']
          >
        }
      />
    </nav>
  );
}
