// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Layout } from 'antd';
import { MenuFoldOutlined, MenuUnfoldOutlined } from '@ant-design/icons';
import { useEffect, useState } from 'react';
import { RAIL_MAX_WIDTH, RAIL_MIN_WIDTH } from '../hooks/useRailWidth';
import type { Principal } from '../api/api';
import type { RailStatus } from '../hooks/useRailStatus';
import { t } from '../i18n/i18n';
import type { Tab } from '../tabs';
import { ConsoleMenu } from './ConsoleMenu';
import { MeCard } from './MeCard';
import { TenantSwitcher } from './TenantSwitcher';
import { useRailResizeGesture } from './useRailResizeGesture';

/** The compact tier's width, and how far it opens when the operator hovers or tabs into it. */
const RAIL_COMPACT_WIDTH = 64;
const RAIL_FLYOUT_WIDTH = 208;

/**
 * The navigation rail is a split pane whose gesture is zero-reflow: while the pointer is down, the rail and
 * the screen beside it do not move. A single accent guide line follows the pointer and a small pill reads
 * the target width; nothing in the document is laid out again until the pointer is released, when the new
 * width is committed once. This is deliberately different from resizing the Sider on every move: the rail
 * is its own component, but a wide table beside it still has to reflow, and on a large display that is the
 * one cost a drag cannot hide.
 */
export function RailPane(props: {
  selected: Tab;
  onSelect: (next: Tab) => void;
  visible: (tab: Tab) => boolean;
  compact: boolean;
  tenant: string;
  onTenantChanged: () => Promise<void>;
  who: Principal;
  onSignOut: () => Promise<void>;
  status: RailStatus;
  /** The operator's remembered choice to run the rail as an icon strip; independent of `compact`. */
  manuallyCollapsed: boolean;
  onToggleCollapsed: () => void;
}) {
  const {
    railRef,
    railHandleRef,
    guideRef,
    guideBadgeRef,
    railWidth,
    dragging,
    liveRailWidth,
    endRailDrag,
    onPointerDown,
    onPointerMove,
    onPointerEnd,
    onKeyDown,
    onDoubleClick,
  } = useRailResizeGesture(props.compact);
  /** The compact tier hides the labels; hovering or focusing the rail opens them without a click. */
  const [flyout, setFlyout] = useState(false);

  // Widening out of the compact tier closes the flyout again: an opened icon rail on a wide screen would
  // sit beside the full-width rail it had replaced for no reason.
  useEffect(() => {
    if (!props.compact || props.manuallyCollapsed) {
      setFlyout(false);
    }
  }, [props.compact, props.manuallyCollapsed]);

  // The opened-labels affordance belongs to the compact tier only. Hovering a full-width rail must leave
  // it exactly as it is: treating every hover as "opened" would put the overlay styles on the wide rail
  // and drag its splitter out from under the pointer. A manually collapsed rail is a fixed strip: no peek.
  const flyoutOpen = props.compact && !props.manuallyCollapsed && flyout;
  const collapsed = props.manuallyCollapsed || (props.compact && !flyout);
  const siderWidth = collapsed ? RAIL_COMPACT_WIDTH : flyoutOpen ? RAIL_FLYOUT_WIDTH : railWidth;

  return (
    <>
      <Layout.Sider
        ref={railRef}
        // Same contract as ConsoleMenu: colours come from --lp-* variables, so the rc-menu theme stays
        // 'light' on purpose and supplies structure only.
        theme="light"
        className={`lp-rail${collapsed ? ' lp-rail--compact' : ''}${flyoutOpen ? ' lp-rail--flyout' : ''}`}
        width={siderWidth}
        collapsedWidth={RAIL_COMPACT_WIDTH}
        collapsed={false}
        trigger={null}
        onMouseEnter={() => {
          if (props.compact && !props.manuallyCollapsed) {
            setFlyout(true);
          }
        }}
        onMouseLeave={() => setFlyout(false)}
        onFocusCapture={() => {
          if (props.compact) {
            setFlyout(true);
          }
        }}
        onBlurCapture={(event) => {
          if (
            event.relatedTarget instanceof Node &&
            !event.currentTarget.contains(event.relatedTarget)
          ) {
            setFlyout(false);
          }
        }}
      >
        <TenantSwitcher
          tenant={props.tenant}
          compact={collapsed}
          onTenantChanged={props.onTenantChanged}
        />
        <ConsoleMenu
          selected={props.selected}
          onSelect={props.onSelect}
          visible={props.visible}
          inlineCollapsed={collapsed}
          status={props.status}
        />
        {/* The account and the collapse control are pinned below the menu, always reachable without
            scrolling the navigation. */}
        <div className="lp-rail-foot">
          <MeCard who={props.who} onSignOut={props.onSignOut} compact={collapsed} />
          <button
            type="button"
            className="lp-rail-collapse"
            aria-label={props.manuallyCollapsed ? t('nav.expandRail') : t('nav.collapseRail')}
            onClick={props.onToggleCollapsed}
          >
            {props.manuallyCollapsed ? <MenuUnfoldOutlined /> : <MenuFoldOutlined />}
          </button>
        </div>
        {props.compact || props.manuallyCollapsed ? null : (
          <hr
            ref={railHandleRef}
            className="lp-rail-resizer"
            // The handle carries slider semantics: without the role, the value attributes and the arrow
            // keys below are invisible to a screen reader, which hears a generic separator instead.
            role="slider"
            aria-label={t('nav.resize')}
            aria-orientation="vertical"
            aria-valuemin={RAIL_MIN_WIDTH}
            aria-valuemax={RAIL_MAX_WIDTH}
            aria-valuenow={dragging ? liveRailWidth.current : railWidth}
            aria-valuetext={`${dragging ? liveRailWidth.current : railWidth}px`}
            tabIndex={0}
            data-dragging={dragging}
            onPointerDown={onPointerDown}
            onPointerMove={onPointerMove}
            onPointerUp={onPointerEnd}
            onPointerCancel={onPointerEnd}
            onLostPointerCapture={endRailDrag}
            onKeyDown={onKeyDown}
            onDoubleClick={onDoubleClick}
          />
        )}
      </Layout.Sider>
      <div ref={guideRef} className="lp-rail-guide" aria-hidden="true">
        <span ref={guideBadgeRef} className="lp-rail-guide-badge" />
      </div>
    </>
  );
}
