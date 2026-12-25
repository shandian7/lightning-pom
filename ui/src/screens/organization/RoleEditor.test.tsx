// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntApp, Modal } from 'antd';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ReactNode } from 'react';
import { RoleEditor, mergedRoleActions } from './RoleEditor';
import type { MenuView, RoleView } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';

/**
 * The editor's action list has two sources: the menus carry their own required actions, and the operator
 * can tick anything else by hand. These cases pin the split - a hand-ticked action survives a menu switch,
 * while an action that only ever came from a button menu goes with it. Stored PAGE actions have no
 * menu-derived action code and must survive until explicitly removed.
 */

const MENUS: MenuView[] = [
  {
    code: 'scripts',
    kind: 'PAGE',
    parentCode: null,
    route: null,
    titleKey: 'nav.scripts',
    actionCode: null,
    orderNo: 1,
  },
  {
    code: 'builds',
    kind: 'PAGE',
    parentCode: null,
    route: null,
    titleKey: 'nav.builds',
    actionCode: null,
    orderNo: 2,
  },
  {
    code: 'scripts.run',
    kind: 'BUTTON',
    parentCode: 'scripts',
    route: null,
    titleKey: 'scripts.run',
    actionCode: 'RUN_SCRIPTS',
    orderNo: 3,
  },
];

const TEMPLATE: RoleView = {
  id: 'r-template',
  slug: 'delivery',
  nameKey: 'role.template.delivery',
  builtin: true,
  version: 1,
  actions: ['READ_SCRIPTS', 'READ_BUILDS'],
  menus: [],
  scopes: {},
};

// The menus dropdown's labels are the sidebar's own words (rolePageLabel) over the code; the actions
// dropdown's are bare codes. The picks below match these texts, not indices.
const BUILDS_OPTION = '构建任务 · builds';
const SCRIPTS_RUN_OPTION = 'scripts.run → RUN_SCRIPTS';

function role(over: Partial<RoleView> = {}): RoleView {
  return { ...TEMPLATE, id: 'r-1', builtin: false, ...over };
}

const report: Reporter = () => () => {};

function json(body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  });
}

beforeEach(() => {
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string | URL, init?: RequestInit) => {
      const text = String(url);
      if (text === '/api/v1/roles' && (init?.method ?? 'GET') === 'POST') {
        return Promise.resolve(json(role()));
      }
      return Promise.resolve(json({ records: [], total: 0, size: 10, current: 1, pages: 0 }));
    }),
  );
});

afterEach(async () => {
  // antd's modal confirm schedules its destroy/motion work after click. Let that work finish while the
  // jsdom window still exists before testing-library tears the tree down; otherwise the next test file can
  // inherit a scheduler callback whose global `window` has already gone away.
  await act(async () => {
    await new Promise((resolve) => setTimeout(resolve, 0));
  });
  cleanup();
  document.querySelectorAll('.ant-modal-root').forEach((node) => {
    node.remove();
  });
  vi.unstubAllGlobals();
});

function renderEditor(ui: ReactNode) {
  return render(
    <AntApp>
      <FailureReporterProvider report={report}>{ui}</FailureReporterProvider>
    </AntApp>,
  );
}

/** The form's comboboxes in render order: menus, actions, template. */
function boxes(): HTMLElement[] {
  return screen.getAllByRole('combobox');
}

/**
 * Open the i-th select's dropdown if it is not already open, then pick the option whose text is exactly
 * `label`. antd portals the dropdown away from its select, and in jsdom a dropdown that has opened is
 * never closed again - outside clicks, blur and re-opening do nothing - so several can be open at once
 * and the most recently opened one is not necessarily the select this call targets. The option is
 * therefore resolved by exact text across every open dropdown; menus labels carry the ' · '/' → '
 * separators and actions are bare codes, so the two never collide, and a text that matches two open
 * dropdowns fails the case instead of clicking an arbitrary one.
 */
async function pick(selectIndex: number, label: string) {
  const box = boxes()[selectIndex] as HTMLElement;
  fireEvent.mouseDown(box.closest('.ant-select-selector') ?? box);
  const visible = [
    ...document.querySelectorAll('.ant-select-dropdown:not(.ant-select-dropdown-hidden)'),
  ] as HTMLElement[];
  const hits = visible.flatMap((dropdown) =>
    [...dropdown.querySelectorAll('.ant-select-item-option')]
      .filter((option) => option.textContent === label)
      .map((option) => option as HTMLElement),
  );
  const [hit] = hits;
  if (hit === undefined) {
    throw new Error(`option ${label} is in no open dropdown`);
  }
  if (hits.length > 1) {
    throw new Error(`option ${label} is ambiguous across ${hits.length} open dropdowns`);
  }
  fireEvent.click(hit);
}

/**
 * The checked tags of the actions select, read inside the select's own root: a document-wide query also
 * matches an option still mounted in a dropdown a previous pick left behind, which is how a missing tag
 * would pass.
 */
function actionTags(): string[] {
  const box = boxes()[1] as HTMLElement;
  const root = box.closest('.ant-select') as HTMLElement;
  return [...root.querySelectorAll('.ant-select-selection-item')].map((t) => t.textContent ?? '');
}

async function settle(): Promise<void> {
  await screen.findByText('菜单权限');
}

describe('the role editor action list', () => {
  it('keeps an action the operator ticked by hand across a menu switch', async () => {
    renderEditor(
      // biome-ignore lint/a11y/useValidAriaRole: RoleEditor's own prop, not an ARIA role
      <RoleEditor
        open
        role={null}
        roles={[TEMPLATE]}
        menus={MENUS}
        onClose={() => {}}
        onSaved={() => {}}
      />,
    );
    await settle();

    // Hand-tick READ_SCRIPTS without selecting the scripts menu, then switch to the builds menu.
    await pick(1, 'READ_SCRIPTS');
    await pick(0, BUILDS_OPTION);

    expect(actionTags()).toEqual(['READ_SCRIPTS']);
  });

  it('drops a menu-derived action when its menu is deselected', async () => {
    renderEditor(
      // biome-ignore lint/a11y/useValidAriaRole: RoleEditor's own prop, not an ARIA role
      <RoleEditor
        open
        role={null}
        roles={[TEMPLATE]}
        menus={MENUS}
        onClose={() => {}}
        onSaved={() => {}}
      />,
    );
    await settle();

    // Selecting the button menu pulls in RUN_SCRIPTS on its own.
    await pick(0, SCRIPTS_RUN_OPTION);
    expect(screen.getAllByText('RUN_SCRIPTS').length).toBeGreaterThan(0);
    // Deselecting the menu takes its action with it - the operator never ticked it.
    await pick(0, SCRIPTS_RUN_OPTION);
    expect(screen.queryAllByText('RUN_SCRIPTS')).toHaveLength(0);
  });

  it('does not let a touch of the actions select make a menu-derived action hand-ticked', async () => {
    renderEditor(
      // biome-ignore lint/a11y/useValidAriaRole: RoleEditor's own prop, not an ARIA role
      <RoleEditor
        open
        role={null}
        roles={[TEMPLATE]}
        menus={MENUS}
        onClose={() => {}}
        onSaved={() => {}}
      />,
    );
    await settle();

    // The button menu carries RUN_SCRIPTS; hand-adding another action reports the whole checked list,
    // the derived one included. The derived one must not enter the manual set, or deselecting the menu
    // could never drop it.
    await pick(0, SCRIPTS_RUN_OPTION);
    await pick(1, 'READ_BUILDS');
    await pick(0, SCRIPTS_RUN_OPTION);

    expect(actionTags()).toEqual(['READ_BUILDS']);
  });

  it('asks before throwing away an unsaved new-role draft', async () => {
    const onClose = vi.fn();
    render(
      <AntApp>
        <FailureReporterProvider report={report}>
          {/* biome-ignore lint/a11y/useValidAriaRole: RoleEditor's own prop, not an ARIA role */}
          <RoleEditor
            open
            role={null}
            roles={[TEMPLATE]}
            menus={MENUS}
            onClose={onClose}
            onSaved={() => {}}
          />
        </FailureReporterProvider>
      </AntApp>,
    );
    await settle();

    fireEvent.change(screen.getAllByRole('textbox')[0] as HTMLElement, {
      target: { value: 'unsaved-role' },
    });
    await screen.findByDisplayValue('unsaved-role');
    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));
    expect(onClose).not.toHaveBeenCalled();

    // Keep editing leaves the drawer open and has not told the parent to close.
    fireEvent.click(await screen.findByRole('button', { name: '再想想' }));
    Modal.destroyAll();
    expect(onClose).not.toHaveBeenCalled();
    expect(screen.getByText('新建角色')).toBeTruthy();

    // The same door now confirms, and the parent's close runs exactly once.
    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));
    fireEvent.click(await screen.findByRole('button', { name: '丢弃修改' }));
    await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
  });

  it('keeps a refused save inside the drawer instead of the shell slot', async () => {
    const shellSlot = vi.fn();
    const report: Reporter = () => shellSlot;
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string | URL, init?: RequestInit) => {
        if (String(url) === '/api/v1/roles/r-1' && init?.method === 'PUT') {
          return new Response(
            JSON.stringify({ error: 'version moved', code: 'ROLE_VERSION_CONFLICT' }),
            { status: 409, headers: { 'Content-Type': 'application/json' } },
          );
        }
        return json({});
      }),
    );
    render(
      <AntApp>
        <FailureReporterProvider report={report}>
          <RoleEditor
            open
            role={role({ slug: 'delivery' })}
            roles={[TEMPLATE]}
            menus={MENUS}
            onClose={() => {}}
            onSaved={() => {}}
          />
        </FailureReporterProvider>
      </AntApp>,
    );
    await settle();

    fireEvent.click(screen.getByRole('button', { name: /保\s*存\s*角\s*色/ }));

    expect(await screen.findByText('这个角色刚被别人改过，重新载入最新状态后再试')).toBeTruthy();
    // The slot is cleared, but the refusal itself never leaves the drawer.
    expect(shellSlot.mock.calls.every(([answer]) => answer === null)).toBe(true);
  });

  it('keeps a stored action that was never ticked in this session', async () => {
    // The role already grants READ_SCRIPTS, which no PAGE menu derives; switching menus must not
    // silently delete an existing permission.
    renderEditor(
      <RoleEditor
        open
        role={role({ actions: ['READ_SCRIPTS'], menus: [] })}
        roles={[TEMPLATE]}
        menus={MENUS}
        onClose={() => {}}
        onSaved={() => {}}
      />,
    );
    await settle();

    expect(screen.getAllByText('READ_SCRIPTS').length).toBeGreaterThan(0);
    await pick(0, BUILDS_OPTION);

    expect(actionTags()).toContain('READ_SCRIPTS');
  });
});

/**
 * The two behaviours that the antd multi-select would not drive reliably under jsdom - unticking, and the
 * submitted payload - are pinned here at the seam the UI itself uses, so they are covered without racing
 * the drawer and dropdown motion.
 */
describe('the action merge the editor submits', () => {
  it('does not resurrect an action the operator unticked', () => {
    // The manual set no longer holds it, so switching menus leaves only what the menus require.
    expect(mergedRoleActions(['READ_BUILDS'], new Set())).toEqual(['READ_BUILDS']);
    // While it is ticked, it survives a switch to a menu that does not carry it.
    expect(mergedRoleActions(['READ_BUILDS'], new Set(['READ_SCRIPTS']))).toEqual([
      'READ_SCRIPTS',
      'READ_BUILDS',
    ]);
  });

  it('submits hand-picked actions unioned with the selected menus’ own', () => {
    const merged = mergedRoleActions(['READ_BUILDS'], ['READ_SCRIPTS']);
    expect([...merged].sort()).toEqual(['READ_BUILDS', 'READ_SCRIPTS']);
  });
});
