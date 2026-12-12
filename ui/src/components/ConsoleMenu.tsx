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
  DownOutlined,
  HddOutlined,
  HomeOutlined,
  KeyOutlined,
  MessageOutlined,
  RightOutlined,
  SettingOutlined,
  TeamOutlined,
} from '@ant-design/icons';
import { Menu, type MenuProps } from 'antd';
import { Badge } from 'antd';
import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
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
  // Section heads fold their members away so a long list can be scanned by its map first. The state lives
  // here, not in rc-menu: a group head is a label rather than a destination, and collapsing it only means
  // the items are not handed to the menu at all.
  const [collapsedGroups, setCollapsedGroups] = useState<ReadonlySet<string>>(new Set());
  // Which ends of the scrolling list still have more screens behind them; drives the edge fades.
  const [overflow, setOverflow] = useState<{ top: boolean; bottom: boolean }>({
    top: false,
    bottom: false,
  });
  const toggleGroup = (key: string) =>
    setCollapsedGroups((current) => {
      const next = new Set(current);
      if (next.has(key)) {
        next.delete(key);
      } else {
        next.add(key);
      }
      return next;
    });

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
  type NavEntry =
    | NavLeaf
    | { type: 'group'; groupKey: string; label: ReactNode; children: NavLeaf[] };

  /** The section heads carry no icon and no weight of a destination: they are labels for the scan, the
   *  items under them are the doors. Each head is also the fold control for its members. */
  const groupLabel = (groupKey: string, text: string) => {
    const folded = collapsedGroups.has(groupKey);
    return (
      <button
        type="button"
        // The head lives inside the ul[role="menu"], whose required children are menu items; a bare
        // button there trips aria-required-children. Exposed as a menuitem, its expand state reads as
        // what it does - it folds and unfolds the members below it.
        role="menuitem"
        className="lp-nav-group-toggle"
        aria-expanded={!folded}
        onClick={(event) => {
          // The head sits above the menu's item handlers; keep the press out of the selection path.
          event.stopPropagation();
          toggleGroup(groupKey);
        }}
      >
        <span className="lp-nav-group">{text}</span>
        {folded ? <RightOutlined aria-hidden /> : <DownOutlined aria-hidden />}
      </button>
    );
  };

  const items: NavEntry[] = [
    { key: 'home', label: t('nav.home'), icon: <HomeOutlined /> },
    {
      type: 'group',
      groupKey: 'ops',
      label: groupLabel('ops', t('nav.group.ops')),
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
      groupKey: 'delivery',
      label: groupLabel('delivery', t('nav.group.delivery')),
      children: [
        { key: 'scripts', label: t('nav.scripts'), icon: <CodeOutlined /> },
        { key: 'builds', label: t('nav.builds'), icon: <BuildOutlined /> },
        { key: 'pipelines', label: t('nav.pipelines'), icon: <BranchesOutlined /> },
        { key: 'registries', label: t('nav.registries'), icon: <ContainerOutlined /> },
      ],
    },
    {
      type: 'group',
      groupKey: 'ai',
      label: groupLabel('ai', t('nav.group.ai')),
      children: [
        { key: 'ai', label: t('nav.ai'), icon: <MessageOutlined /> },
        { key: 'mcp', label: t('nav.mcp'), icon: <ApiOutlined /> },
        { key: 'kb', label: t('nav.kb'), icon: <BookOutlined /> },
      ],
    },
    {
      type: 'group',
      groupKey: 'platform',
      label: groupLabel('platform', t('nav.group.platform')),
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
      if (children.length === 0) {
        return null;
      }
      return {
        ...entry,
        // A folded head keeps its place in the scan but hands no members to the menu.
        children: collapsedGroups.has(entry.groupKey) ? [] : children,
      };
    }
    return visible(entry.key) ? entry : null;
  };

  const evaluateOverflow = useCallback(() => {
    const el = navRef.current;
    if (el === null) {
      return;
    }
    const top = el.scrollTop > 4;
    const bottom = el.scrollHeight - el.scrollTop - el.clientHeight > 4;
    setOverflow((current) =>
      current.top === top && current.bottom === bottom ? current : { top, bottom },
    );
  }, []);

  useEffect(() => {
    evaluateOverflow();
    const el = navRef.current;
    if (el === null) {
      return;
    }
    el.addEventListener('scroll', evaluateOverflow, { passive: true });
    const observer = new ResizeObserver(evaluateOverflow);
    observer.observe(el);
    return () => {
      el.removeEventListener('scroll', evaluateOverflow);
      observer.disconnect();
    };
  }, [evaluateOverflow]);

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

  // rc-menu forwards any field it does not recognise straight onto the DOM node, which warns in the
  // console for a camelCase name like groupKey. The key exists only to drive the fold state, so the
  // entries handed to the menu carry the standard shape again.
  const menuItems = items
    .map(filterVisible)
    .filter((item): item is NavEntry => item !== null)
    .map((entry) =>
      'type' in entry
        ? { type: 'group' as const, label: entry.label, children: entry.children }
        : entry,
    );

  return (
    <nav
      ref={navRef}
      className={`lp-nav${overflow.top ? ' lp-nav--top' : ''}${overflow.bottom ? ' lp-nav--bottom' : ''}`}
      aria-label={t('nav.label')}
    >
      <Menu
        // `light` on purpose: the nav paints every colour from --lp-* variables in styles.css, so rc-menu's
        // own theme only supplies structure. Following the console theme here would risk a second paint.
        theme="light"
        mode="inline"
        inlineCollapsed={props.inlineCollapsed}
        inlineIndent={12}
        selectedKeys={[props.selected]}
        onClick={({ key }) => props.onSelect(key as Tab)}
        items={menuItems as NonNullable<MenuProps['items']>}
      />
    </nav>
  );
}
