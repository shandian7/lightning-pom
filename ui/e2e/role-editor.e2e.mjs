// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { BASE, freshContext, openBrowser, requireEnv } from './support.mjs';

/**
 * The role editor's action list, in a real browser. These are the two behaviours the jsdom suite could
 * not drive reliably - the antd multi-select under the drawer's entry motion - so they are asked of the
 * real control surface instead: a hand-ticked action survives a menu switch, an unticked one does not
 * come back, and the submitted payload is the union of the two sources.
 *
 * The case creates its own role (unique slug) and deletes it afterwards, so a run leaves no residue.
 */

const uniqueSlug = () => `e2e-role-${Date.now().toString(36)}`;

async function signIn(page) {
  await page.goto(BASE, { waitUntil: 'domcontentloaded' });
  await page.locator('input[autocomplete="username"]').fill(process.env.LIGHTNINGPOM_E2E_LOGIN);
  await page
    .locator('input[autocomplete="current-password"]')
    .fill(process.env.LIGHTNINGPOM_E2E_PASSWORD);
  await page.getByRole('button', { name: /进入控制台/ }).click();
  await page.locator('li.ant-menu-item').first().waitFor();
}

/** Opens the role editor's new-role drawer and fills the slug. */
async function openNewRole(page, slug) {
  await page.goto(`${BASE}/#/org/roles`, { waitUntil: 'domcontentloaded' });
  const content = page.locator('.ant-layout-content');
  await content.locator('.ant-card').first().waitFor({ state: 'visible', timeout: 15_000 });
  await page.getByRole('button', { name: /新建角色/ }).click();
  const drawer = page.locator('.ant-drawer-open');
  await drawer.waitFor();
  await drawer.locator('input[autocomplete="off"], input').first().waitFor({ state: 'visible' });
  await drawer.locator('input[placeholder="delivery-operator"]').fill(slug);
  // Let the drawer's entry motion finish: clicking mid-animation makes Playwright retry until timeout.
  await page.waitForTimeout(600);
  return drawer;
}

/** The drawer's selects in render order: menus, actions, template. */
function selects(drawer) {
  return drawer.locator('.ant-select');
}

async function openSelect(page, select) {
  // Collapse a previous portal without Escape (Escape belongs to the drawer's dirty-close path).
  await page.locator('.ant-drawer-open .ant-drawer-title').click();
  const input = select.locator('input');
  await input.click();
  const dropdown = page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden)').last();
  const option = dropdown.locator('.ant-select-item-option').first();
  await option.waitFor({ state: 'visible' });
  return dropdown;
}

/** Picks the option carrying `text` in the given select, returning the text it picked. */
async function pickOption(page, select, text) {
  const dropdown = await openSelect(page, select);
  // Template and menu selects can be readonly (keyboard selection only); typing into their input is not
  // allowed. Click the option directly when the input is readonly, and filter searchable selects first
  // because the action list is long and virtualised.
  const input = select.locator('input');
  if ((await input.getAttribute('readonly')) === null) {
    await input.fill(text);
  }
  const option = dropdown.locator('.ant-select-item-option', { hasText: text }).first();
  await option.waitFor({ state: 'visible' });
  await option.click();
  await page.waitForTimeout(150);
  return text;
}

test('a hand-ticked role action survives a menu switch and an unticked one stays gone', async (t) => {
  if (
    !requireEnv(
      t,
      ['LIGHTNINGPOM_E2E_LOGIN', 'LIGHTNINGPOM_E2E_PASSWORD'],
      'the role editor chain needs an operator login',
    )
  ) {
    return;
  }
  const browser = await openBrowser(t);
  if (browser === null) {
    return;
  }
  const context = await freshContext(browser);
  const slug = uniqueSlug();
  try {
    const page = await context.newPage();
    await signIn(page);
    const drawer = await openNewRole(page, slug);
    const menus = selects(drawer).nth(0);
    const actions = selects(drawer).nth(1);

    // Tick the first action by hand, then switch the menu: the hand-picked action must stay.
    const picked = await pickOption(page, actions, await firstOptionText(page, actions));
    await expectTag(drawer, picked, true);
    const menu = await firstOptionText(page, menus);
    await pickOption(page, menus, menu);
    await expectTag(drawer, picked, true);

    // Untick it, then switch the menu again: it must not come back.
    await pickOption(page, actions, picked);
    await pickOption(page, menus, menu);
    await expectTag(drawer, picked, false);
  } finally {
    await context.close();
    await browser.close();
  }
});

test('the role editor submits the union of hand-picked and menu-derived actions', async (t) => {
  if (
    !requireEnv(
      t,
      ['LIGHTNINGPOM_E2E_LOGIN', 'LIGHTNINGPOM_E2E_PASSWORD'],
      'the role editor chain needs an operator login',
    )
  ) {
    return;
  }
  const browser = await openBrowser(t);
  if (browser === null) {
    return;
  }
  const context = await freshContext(browser);
  const slug = uniqueSlug();
  try {
    const page = await context.newPage();
    await signIn(page);
    const drawer = await openNewRole(page, slug);
    const menus = selects(drawer).nth(0);
    const actions = selects(drawer).nth(1);

    const picked = await firstOptionText(page, actions);
    await pickOption(page, actions, picked);
    const menu = await firstOptionText(page, menus);
    await pickOption(page, menus, menu);
    // A new role clones the selected template's scopes, which are required by the create endpoint.
    const template = selects(drawer).nth(2);
    const templateName = await firstOptionText(page, template);
    await pickOption(page, template, templateName);

    const saved = page.waitForResponse(
      (answer) => answer.url().endsWith('/api/v1/roles') && answer.request().method() === 'POST',
    );
    const save = page
      .locator('.ant-drawer-open')
      .getByRole('button', { name: /保\s*存\s*角\s*色/ });
    await save.waitFor({ state: 'visible' });
    await save.click();
    const response = await saved;
    assert.equal(response.status(), 201, `role creation failed: ${await response.text()}`);
    const body = await response.json();
    assert.ok(Array.isArray(body.actions), 'the created role carries an actions list');
    assert.ok(
      body.actions.includes(picked),
      `the hand-picked action is in the payload: ${body.actions}`,
    );
    assert.equal(body.menus.length, 1, 'the selected menu is in the payload');

    // Leave no residue through the same authenticated browser context. The API request context inherits
    // the session cookie but still needs the CSRF handshake every write requires.
    const csrfResponse = await context.request.get(`${BASE}/api/v1/csrf`);
    assert.equal(csrfResponse.ok(), true, `CSRF handshake failed: ${csrfResponse.status()}`);
    const csrf = await csrfResponse.json();
    const cleanup = await context.request.delete(`${BASE}/api/v1/roles/${body.id}`, {
      headers: { [csrf.headerName]: csrf.token },
    });
    assert.ok(cleanup.ok(), `role cleanup failed: ${cleanup.status()} ${await cleanup.text()}`);
  } finally {
    await context.close();
    await browser.close();
  }
});

async function firstOptionText(page, select) {
  const dropdown = await openSelect(page, select);
  const first = dropdown.locator('.ant-select-item-option').first();
  return ((await first.textContent()) ?? '').trim();
}

async function expectTag(drawer, text, present) {
  const tags = drawer.locator('.ant-select-selection-item-content', { hasText: text });
  const count = await tags.count();
  if (present) {
    assert.ok(count > 0, `the action "${text}" should still be selected`);
  } else {
    assert.equal(count, 0, `the action "${text}" should not come back`);
  }
}
