import {
  ApiOutlined,
  AuditOutlined,
  BellOutlined,
  BookOutlined,
  BranchesOutlined,
  BuildOutlined,
  CloudUploadOutlined,
  CodeOutlined,
  ContainerOutlined,
  HddOutlined,
  HomeOutlined,
  KeyOutlined,
  MessageOutlined,
  SettingOutlined,
  TeamOutlined,
} from '@ant-design/icons';
import { Menu, type MenuProps } from 'antd';
import { Badge } from 'antd';
import { useLayoutEffect, useRef, type ReactNode } from 'react';
import type { RailStatus } from '../hooks/useRailStatus';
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
  /** Ambient status dots beside the two screens that carry live state. */
  status?: RailStatus;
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
  type NavLeaf = { key: Tab; label: ReactNode; icon: ReactNode; title?: string };
  type NavEntry = NavLeaf | { type: 'group'; label: ReactNode; children: NavLeaf[] };

  /** The section heads carry no icon and no weight of a destination: they are labels for the scan, the
   *  items under them are the doors. */
  const groupLabel = (text: string) => <span className="lp-nav-group">{text}</span>;

  const items: NavEntry[] = [
    { key: 'home', label: t('nav.home'), icon: <HomeOutlined /> },
    {
      type: 'group',
      label: groupLabel(t('nav.group.ops')),
      children: [
        { key: 'agents', label: t('nav.agents'), icon: <HddOutlined /> },
        { key: 'assets', label: t('nav.assets'), icon: <KeyOutlined /> },
        {
          key: 'alerts',
          // A firing alert shows a dot here and nowhere else in the rail; the count arrives with the
          // backend's activeFiring field later. The plain-string title is what the collapsed rail's
          // hover tooltip reads - the label itself is JSX (the Badge), and an explicit title keeps
          // the tooltip to one clean line of text.
          title: t('nav.alerts'),
          label: (
            <Badge dot={props.status?.alertActive} title={t('nav.alerts')}>
              <span>{t('nav.alerts')}</span>
            </Badge>
          ),
          icon: <BellOutlined />,
        },
      ],
    },
    {
      type: 'group',
      label: groupLabel(t('nav.group.ai')),
      children: [
        { key: 'ai', label: t('nav.ai'), icon: <MessageOutlined /> },
        { key: 'mcp', label: t('nav.mcp'), icon: <ApiOutlined /> },
        { key: 'kb', label: t('nav.kb'), icon: <BookOutlined /> },
      ],
    },
    {
      type: 'group',
      label: groupLabel(t('nav.group.delivery')),
      children: [
        { key: 'scripts', label: t('nav.scripts'), icon: <CodeOutlined /> },
        { key: 'builds', label: t('nav.builds'), icon: <BuildOutlined /> },
        { key: 'pipelines', label: t('nav.pipelines'), icon: <BranchesOutlined /> },
        { key: 'registries', label: t('nav.registries'), icon: <ContainerOutlined /> },
      ],
    },
    {
      type: 'group',
      label: groupLabel(t('nav.group.platform')),
      children: [
        { key: 'audit', label: t('nav.audit'), icon: <AuditOutlined /> },
        { key: 'org', label: t('nav.org'), icon: <TeamOutlined /> },
        { key: 'system', label: t('nav.system'), icon: <SettingOutlined /> },
        {
          key: 'upgrades',
          title: t('nav.upgrades'),
          label: (
            <Badge dot={props.status?.upgradeAvailable} title={t('nav.upgrades')}>
              <span>{t('nav.upgrades')}</span>
            </Badge>
          ),
          icon: <CloudUploadOutlined />,
        },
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
        inlineIndent={12}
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
