// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { AxeBuilder } from '@axe-core/playwright';
import { BASE, freshContext, openBrowser, requireEnv } from './support.mjs';

const LOGIN = /进入控制台/;

// WCAG 2.0 A/AA plus the 2.1 additions this console leans on (reflow, target size,
// non-text contrast). The older pair alone let 2.1-only failures land silently.
const AXE_TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'];

async function signIn(page) {
  await page.goto(BASE, { waitUntil: 'domcontentloaded' });
  await page.locator('input[autocomplete="username"]').fill(process.env.LIGHTNINGPOM_E2E_LOGIN);
  await page
    .locator('input[autocomplete="current-password"]')
    .fill(process.env.LIGHTNINGPOM_E2E_PASSWORD);
  await page.getByRole('button', { name: LOGIN }).click();
  await page.locator('.lp-shell').waitFor({ state: 'visible', timeout: 20_000 });
  await page.locator('.ant-layout-content').waitFor({ state: 'visible' });
}

async function assertNoSeriousViolations(page, label) {
  const result = await new AxeBuilder({ page }).withTags(AXE_TAGS).analyze();
  const blocking = result.violations.filter(
    (violation) => violation.impact === 'serious' || violation.impact === 'critical',
  );
  assert.equal(blocking.length, 0, `${label}: ${JSON.stringify(blocking, null, 2)}`);
}

const ROUTES = [
  ['home', '#/home'],
  ['ai', '#/ai'],
  ['mcp', '#/mcp'],
  ['kb', '#/kb'],
  ['agents', '#/agents'],
  ['assets', '#/assets'],
  ['scripts', '#/scripts'],
  ['builds', '#/builds'],
  ['pipelines', '#/pipelines'],
  ['registries', '#/registries'],
  ['alerts', '#/alerts'],
  ['audit', '#/audit'],
  ['org', '#/org'],
  ['upgrades', '#/upgrades'],
  ['system', '#/system'],
  ['me', '#/me'],
];

/**
 * The automated accessibility gate. It does not replace a manual screen-reader pass, but it stops the
 * known classes of failure (contrast, names, roles, structure) from landing silently on the screens
 * operators use every day. Only serious/critical violations fail; moderate/minor are printed so a later
 * cleanup has a lead without turning this suite red for cosmetic debt.
 */
test('the signed-out gate has no serious axe violations', async (t) => {
  const browser = await openBrowser(t);
  if (browser === null) {
    return;
  }
  const context = await freshContext(browser);
  try {
    const page = await context.newPage();
    await page.goto(BASE, { waitUntil: 'domcontentloaded' });
    await page.locator('#lightningpom-shell').waitFor();
    await page.locator('input[autocomplete="username"]').waitFor({ state: 'visible' });

    const result = await new AxeBuilder({ page }).withTags(AXE_TAGS).analyze();
    assert.equal(
      result.violations.filter(
        (violation) => violation.impact === 'serious' || violation.impact === 'critical',
      ).length,
      0,
      JSON.stringify(result.violations, null, 2),
    );
  } finally {
    await context.close();
    await browser.close();
  }
});

test('the enrollment modal portal has no serious axe violations', async (t) => {
  if (
    !requireEnv(
      t,
      ['LIGHTNINGPOM_E2E_LOGIN', 'LIGHTNINGPOM_E2E_PASSWORD'],
      'the portal accessibility scan needs an operator login',
    )
  ) {
    return;
  }
  const browser = await openBrowser(t);
  if (browser === null) {
    return;
  }
  const context = await freshContext(browser);
  try {
    const page = await context.newPage();
    await signIn(page);
    await page.goto(`${BASE}/#/agents`, { waitUntil: 'domcontentloaded' });
    await page.locator('.ant-layout-content').waitFor();
    await page
      .getByRole('button', { name: /纳\s*管/ })
      .first()
      .click();
    const dialog = page.getByRole('dialog');
    await dialog.waitFor();

    const result = await new AxeBuilder({ page }).withTags(AXE_TAGS).analyze();
    const blocking = result.violations.filter(
      (violation) => violation.impact === 'serious' || violation.impact === 'critical',
    );
    assert.equal(blocking.length, 0, JSON.stringify(blocking, null, 2));
  } finally {
    await context.close();
    await browser.close();
  }
});

test('all thirteen screens have no serious axe violations', async (t) => {
  if (
    !requireEnv(
      t,
      ['LIGHTNINGPOM_E2E_LOGIN', 'LIGHTNINGPOM_E2E_PASSWORD'],
      'the accessibility scan needs an operator login',
    )
  ) {
    return;
  }
  const browser = await openBrowser(t);
  if (browser === null) {
    return;
  }
  const context = await freshContext(browser);
  try {
    const page = await context.newPage();
    await signIn(page);

    for (const [name, route] of ROUTES) {
      await page.goto(`${BASE}/${route}`, { waitUntil: 'domcontentloaded' });
      await page.locator('.ant-layout-content').waitFor();
      // Lazy screens and their first reads settle just after the route paints; scanning earlier would
      // measure a skeleton rather than the screen.
      await page.waitForTimeout(700);
      await assertNoSeriousViolations(page, `${name} (${route})`);
    }
  } finally {
    await context.close();
    await browser.close();
  }
});

test('the 403 result and mobile navigation drawer have no serious axe violations', async (t) => {
  if (
    !requireEnv(
      t,
      ['LIGHTNINGPOM_E2E_LOGIN', 'LIGHTNINGPOM_E2E_PASSWORD'],
      'the 403 and mobile navigation scans need an operator login',
    )
  ) {
    return;
  }
  const browser = await openBrowser(t);
  if (browser === null) return;
  const context = await freshContext(browser, { width: 390, height: 844 });
  try {
    const page = await context.newPage();
    await signIn(page);
    // A 200 snapshot with one visible menu makes the shell redirect a denied fragment to that first
    // menu, not render the Result. Intercept the permission read itself as a refusal to exercise the
    // shell's actual "console closed" 403 branch and its retry action.
    await page.route('**/api/v1/me/permissions', async (route) => {
      await route.fulfill({
        status: 403,
        contentType: 'application/json',
        body: JSON.stringify({
          error: 'permission read refused for the accessibility scan',
          code: 'FORBIDDEN',
        }),
      });
    });
    await page.goto(`${BASE}/#/me`, { waitUntil: 'domcontentloaded' });
    await page.locator('.lp-shell').waitFor();
    await page
      .getByText('权限读取失败；在读取成功前控制台不开放。')
      .first()
      .waitFor({ timeout: 15_000 });
    await assertNoSeriousViolations(page, '403 result');
    await page.unroute('**/api/v1/me/permissions');
    // A full reload resets the provider's failed permission state; hash navigation alone would keep
    // the closed console mounted, so there would be no header/menu button to find.
    await page.goto(`${BASE}/#/agents`, { waitUntil: 'domcontentloaded' });
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.locator('.ant-layout-content').waitFor();
    await page.getByRole('button', { name: '打开导航菜单' }).first().click();
    const drawer = page.locator('.ant-drawer-open');
    await drawer.waitFor({ state: 'visible' });
    // rc-motion fades and translates the panel. Axe composites ancestor opacity, so scanning a
    // half-open frame reports false contrast on tokens that pass once the panel settles.
    await page.waitForFunction(() => {
      const panel = document.querySelector('.ant-drawer-open .ant-drawer-content-wrapper');
      return (
        panel !== null &&
        getComputedStyle(panel).opacity === '1' &&
        getComputedStyle(panel).transform === 'none'
      );
    });
    await assertNoSeriousViolations(page, 'mobile navigation drawer');
  } finally {
    await context.close();
    await browser.close();
  }
});

test('the role editor drawer and an open select portal have no serious axe violations', async (t) => {
  if (
    !requireEnv(
      t,
      ['LIGHTNINGPOM_E2E_LOGIN', 'LIGHTNINGPOM_E2E_PASSWORD'],
      'the role drawer accessibility scan needs an operator login',
    )
  ) {
    return;
  }
  const browser = await openBrowser(t);
  if (browser === null) return;
  const context = await freshContext(browser);
  try {
    const page = await context.newPage();
    await signIn(page);
    await page.goto(`${BASE}/#/org/roles`, { waitUntil: 'domcontentloaded' });
    await page
      .getByRole('button', { name: /新建角色/ })
      .first()
      .click();
    const drawer = page.locator('.ant-drawer-open');
    await drawer.waitFor({ state: 'visible' });
    await page.waitForTimeout(400);
    await assertNoSeriousViolations(page, 'role editor drawer');

    await drawer.locator('.ant-select').nth(2).locator('input').click();
    const options = page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden)');
    await options.waitFor({ state: 'visible' });
    await assertNoSeriousViolations(page, 'role template select portal');
  } finally {
    await context.close();
    await browser.close();
  }
});

test('reduced motion leaves no serious axe violations on the dense screens', async (t) => {
  if (
    !requireEnv(
      t,
      ['LIGHTNINGPOM_E2E_LOGIN', 'LIGHTNINGPOM_E2E_PASSWORD'],
      'the reduced-motion scan needs an operator login',
    )
  ) {
    return;
  }
  const browser = await openBrowser(t);
  if (browser === null) return;
  const context = await freshContext(browser);
  try {
    const page = await context.newPage();
    // The stylesheet disables transitions under this preference; scanning with it on verifies both
    // that rule and the settled layout it produces, which is what a vestibular-sensitive operator sees.
    await page.emulateMedia({ reducedMotion: 'reduce' });
    await signIn(page);
    for (const [name, route] of [
      ['home', '#/home'],
      ['agents', '#/agents'],
      ['org', '#/org'],
    ]) {
      await page.goto(`${BASE}/${route}`, { waitUntil: 'domcontentloaded' });
      await page.locator('.ant-layout-content').waitFor();
      await page.waitForTimeout(700);
      await assertNoSeriousViolations(page, `${name} (reduced motion)`);
    }
    // 200% text: use the console's own control, not a raw style injection. The header's text-size
    // Segmented writes the versioned preference and zooms the document root, which is the same path an
    // operator takes. The scan proves the dense screen keeps its layout and contrast at the largest size.
    await page.goto(`${BASE}/#/agents`, { waitUntil: 'domcontentloaded' });
    await page.locator('.ant-layout-content').waitFor();
    // The header's text-size control is an antd Segmented: the option is a real single-choice radio, but its
    // input is visually hidden and only the item's label is on screen. Clicking the visible label drives
    // that same input - the path an operator takes.
    await page.getByText('200%', { exact: true }).first().click();
    await page.waitForFunction(() => document.documentElement.style.zoom === '2');
    await page.waitForTimeout(700);
    await assertNoSeriousViolations(page, 'agents (200% text)');
    // Reset for the next test in this worker. From 150% upward the inline groups give way to the
    // preferences drawer (the header cannot carry three Segmented controls at that width), so the reset
    // takes the same path an operator would.
    const prefs = page.getByRole('button', { name: '偏好' });
    if (await prefs.isVisible()) {
      await prefs.click();
      const prefsDrawer = page.locator('.lp-prefs-drawer');
      await prefsDrawer.waitFor({ state: 'visible' });
      await prefsDrawer.getByText('100%', { exact: true }).click();
      await page.waitForFunction(() => document.documentElement.style.zoom === '1');
      await page.keyboard.press('Escape');
    } else {
      await page.getByText('100%', { exact: true }).first().click();
    }
  } finally {
    await context.close();
    await browser.close();
  }
});

test('Increase Contrast leaves no serious axe violations on the dense screens', async (t) => {
  if (
    !requireEnv(
      t,
      ['LIGHTNINGPOM_E2E_LOGIN', 'LIGHTNINGPOM_E2E_PASSWORD'],
      'the increase-contrast scan needs an operator login',
    )
  ) {
    return;
  }
  const browser = await openBrowser(t);
  if (browser === null) return;
  const context = await freshContext(browser);
  try {
    const page = await context.newPage();
    // The console reads `prefers-contrast: more` both in CSS variables and in the AntD token builder.
    // Emulating it before sign-in makes the first painted frame use the raised tier too.
    await page.emulateMedia({ contrast: 'more' });
    await signIn(page);
    await page.waitForFunction(() => document.documentElement.dataset.contrast === 'more');
    for (const [name, route] of [
      ['home', '#/home'],
      ['agents', '#/agents'],
      ['org', '#/org'],
    ]) {
      await page.goto(`${BASE}/${route}`, { waitUntil: 'domcontentloaded' });
      await page.locator('.ant-layout-content').waitFor();
      await page.waitForTimeout(700);
      await assertNoSeriousViolations(page, `${name} (increase contrast)`);
    }
  } finally {
    await context.close();
    await browser.close();
  }
});

/**
 * Keyboard navigation. The skip link must be reachable by Tab, become visible on focus and move
 * focus into the content region without rewriting the hash route; the rail splitter must behave as
 * a slider from the keyboard (arrows step, Home/End hit the bounds); and activating a menu item
 * with Enter must move focus to the screen it opened.
 */
test('keyboard navigation reaches content, resizes the rail and follows route changes', async (t) => {
  if (
    !requireEnv(
      t,
      ['LIGHTNINGPOM_E2E_LOGIN', 'LIGHTNINGPOM_E2E_PASSWORD'],
      'the keyboard navigation scan needs an operator login',
    )
  ) {
    return;
  }
  const browser = await openBrowser(t);
  if (browser === null) {
    return;
  }
  const context = await freshContext(browser);
  try {
    const page = await context.newPage();
    await signIn(page);
    // signIn waits for the shell that SignInGate also renders; wait for the signed-in console before
    // navigating/reloading so the session cookie is established.
    await page.locator('.lp-console').waitFor({ state: 'visible', timeout: 20_000 });
    await page.goto(`${BASE}/#/home`, { waitUntil: 'domcontentloaded' });
    await page.locator('.ant-layout-content').waitFor();
    // Reload so the first Tab starts from the document rather than from the sign-in button.
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.locator('.lp-console').waitFor({ state: 'visible', timeout: 20_000 });
    await page.evaluate(() => {
      if (document.activeElement instanceof HTMLElement) {
        document.activeElement.blur();
      }
    });

    let skip = null;
    for (let step = 0; step < 20 && skip === null; step += 1) {
      await page.keyboard.press('Tab');
      const focused = await page.evaluate(() => {
        const el = document.activeElement;
        if (!(el instanceof HTMLElement) || !String(el.className).includes('lp-skip-link')) {
          return null;
        }
        return true;
      });
      if (focused === true) {
        // The link slides in with the stylesheet transition; measure after it has settled.
        await page.waitForFunction(() => {
          const el = document.activeElement;
          return (
            el instanceof HTMLElement &&
            String(el.className).includes('lp-skip-link') &&
            el.getBoundingClientRect().top >= 0
          );
        });
        skip = await page.evaluate(() => {
          const el = document.activeElement;
          if (!(el instanceof HTMLElement)) {
            return null;
          }
          const box = el.getBoundingClientRect();
          return { className: String(el.className), top: box.top, height: box.height };
        });
      }
    }
    assert.ok(skip !== null, 'the skip link is not reachable by Tab from the document start');
    assert.ok(
      skip.top >= 0 && skip.height > 0,
      `the focused skip link is off screen: ${JSON.stringify(skip)}`,
    );
    const hashBefore = await page.evaluate(() => location.hash);
    await page.keyboard.press('Enter');
    const afterSkip = await page.evaluate(() => ({
      id: document.activeElement instanceof HTMLElement ? document.activeElement.id : '',
      hash: location.hash,
    }));
    assert.equal(afterSkip.id, 'lp-main', 'the skip link must focus the content region');
    assert.equal(afterSkip.hash, hashBefore, 'the skip link must not rewrite the route fragment');

    const handle = page.locator('.lp-rail-resizer');
    await handle.focus();
    const expectRailValue = async (expected) => {
      await page.waitForFunction(
        (value) =>
          document.querySelector('.lp-rail-resizer')?.getAttribute('aria-valuenow') ===
          String(value),
        expected,
        { timeout: 2_000 },
      );
    };
    const start = Number(await handle.getAttribute('aria-valuenow'));
    await page.keyboard.press('ArrowLeft');
    await expectRailValue(start - 16);
    await page.keyboard.press('ArrowRight');
    await expectRailValue(start);
    await page.keyboard.press('Home');
    await expectRailValue(160);
    await page.keyboard.press('End');
    await expectRailValue(320);
    await page.keyboard.press('ArrowLeft');
    await expectRailValue(304);
    await page.waitForFunction(() => {
      const rail = document.querySelector('.lp-rail');
      return rail !== null && Math.abs(rail.getBoundingClientRect().width - 304) <= 1;
    });

    const menuItem = page.getByRole('menuitem', { name: /Agent 节点/ }).first();
    await menuItem.focus();
    await page.keyboard.press('Enter');
    await page.waitForFunction(() => location.hash === '#/agents');
    await page.locator('.ant-layout-content').waitFor();
    const focusAfterNav = await page.evaluate(() =>
      document.activeElement instanceof HTMLElement ? document.activeElement.id : '',
    );
    assert.equal(
      focusAfterNav,
      'lp-main',
      'activating a menu item must move focus to the content region',
    );
  } finally {
    await context.close();
    await browser.close();
  }
});

/**
 * The typography floor. compactAlgorithm re-derives the font map and at one point left every component
 * that inherits token.fontSize (Segmented, Statistic captions, Typography secondary copy, Descriptions,
 * Pagination, Alert) at 10px while the stylesheet declares 12px as the smallest rung. This walks every
 * route and measures computed sizes on visible leaf text, allowing only the documented 11px monospace
 * page code.
 */
test('no visible text renders below the 12px floor on any screen', async (t) => {
  if (
    !requireEnv(
      t,
      ['LIGHTNINGPOM_E2E_LOGIN', 'LIGHTNINGPOM_E2E_PASSWORD'],
      'the typography floor scan needs an operator login',
    )
  ) {
    return;
  }
  const browser = await openBrowser(t);
  if (browser === null) {
    return;
  }
  const context = await freshContext(browser);
  try {
    const page = await context.newPage();
    await signIn(page);
    for (const [name, route] of ROUTES) {
      await page.goto(`${BASE}/${route}`, { waitUntil: 'domcontentloaded' });
      await page.locator('.ant-layout-content').waitFor();
      await page.waitForTimeout(700);
      const offences = await page.evaluate(() => {
        const found = [];
        for (const el of document.querySelectorAll('body *')) {
          if (el.children.length > 0) continue;
          const text = (el.textContent ?? '').trim();
          if (text === '') continue;
          const style = getComputedStyle(el);
          if (
            style.display === 'none' ||
            style.visibility === 'hidden' ||
            Number(style.opacity) === 0
          ) {
            continue;
          }
          const box = el.getBoundingClientRect();
          if (box.width === 0 || box.height === 0) continue;
          const size = parseFloat(style.fontSize);
          const code = el.closest('.lp-page-code, .lp-tech-code') !== null;
          if (size < (code ? 11 : 12)) {
            found.push(`${size}px ${text.slice(0, 24)}`);
          }
        }
        return found.slice(0, 12);
      });
      assert.deepEqual(
        offences,
        [],
        `${name} (${route}) renders text below the 12px floor: ${JSON.stringify(offences)}`,
      );
    }
  } finally {
    await context.close();
    await browser.close();
  }
});

/**
 * The text-size control is the console's supported path to 200% enlargement. Media queries keep reporting
 * the unscaled viewport while root zoom shrinks the layout width, so the header has to adapt to the width
 * it actually has: a 390px phone at 200% is 195 CSS px. Previously the three inline Segmented groups each
 * wrapped to their own row (a 466px sticky header, 55% of the viewport) and the size control hung 36px off
 * the left edge while document scrollWidth stayed clean. This asserts the compact single row, the drawer
 * that carries the same controls, the KPI column count and that every visible header control stays inside
 * the viewport at 100%, 150% and 200%.
 */
test('elevated text keeps the mobile header compact and the preferences drawer on screen', async (t) => {
  if (
    !requireEnv(
      t,
      ['LIGHTNINGPOM_E2E_LOGIN', 'LIGHTNINGPOM_E2E_PASSWORD'],
      'the elevated-text layout scan needs an operator login',
    )
  ) {
    return;
  }
  const browser = await openBrowser(t);
  if (browser === null) {
    return;
  }
  const context = await freshContext(browser, { width: 390, height: 844 });
  try {
    const page = await context.newPage();
    await signIn(page);
    await page.locator('.lp-kpi-tile').first().waitFor({ timeout: 15_000 });
    const geometry = () =>
      page.evaluate(() => {
        const header = document.querySelector('.lp-header');
        const box = header.getBoundingClientRect();
        const controls = [...header.querySelectorAll('button, .ant-segmented, .lp-brand-title')]
          .filter((el) => {
            const rect = el.getBoundingClientRect();
            return rect.width > 0 && rect.height > 0;
          })
          .map((el) => ({
            label: (el.textContent || el.getAttribute('aria-label') || el.tagName)
              .trim()
              .slice(0, 16),
            rect: el.getBoundingClientRect(),
          }))
          .map(({ label, rect }) => ({ label, left: rect.left, right: rect.right }));
        return {
          headerHeight: box.height,
          outside: controls.filter((c) => c.left < -0.5 || c.right > innerWidth + 0.5),
          columns: new Set(
            [...document.querySelectorAll('.lp-kpi-tile')].map((tile) =>
              Math.round(tile.getBoundingClientRect().left),
            ),
          ).size,
          overflow: document.documentElement.scrollWidth - document.documentElement.clientWidth,
        };
      });

    const base = await geometry();
    assert.ok(
      base.headerHeight <= 64,
      `the compact header grew to ${base.headerHeight}px at 100%: ${JSON.stringify(base)}`,
    );
    assert.equal(
      base.columns,
      2,
      'the phone overview should wrap its six KPI tiles into two columns at 100%',
    );
    assert.deepEqual(
      base.outside,
      [],
      `header controls leave the viewport at 100%: ${JSON.stringify(base.outside)}`,
    );

    for (const [step, zoom] of [
      ['150%', '1.5'],
      ['200%', '2'],
    ]) {
      await page.getByRole('button', { name: '偏好' }).click();
      const drawer = page.locator('.lp-prefs-drawer');
      await drawer.waitFor({ state: 'visible' });
      // rc-motion slides the panel in from the right edge; wait for it to settle so the bounding box is
      // the final one rather than an animating frame.
      await page.waitForFunction(() => {
        const section = document.querySelector('.lp-prefs-drawer');
        if (section === null) return false;
        const box = section.getBoundingClientRect();
        return box.right <= innerWidth + 0.5 && box.left >= -0.5;
      });
      const panel = await page.evaluate(() => {
        const section = document.querySelector('.lp-prefs-drawer');
        const box = section.getBoundingClientRect();
        const clipped = [...section.querySelectorAll('.ant-segmented-item-label')]
          .filter((el) => el.scrollWidth > el.clientWidth + 1)
          .map((el) => el.textContent);
        return { left: box.left, right: box.right, clipped };
      });
      assert.ok(
        panel.left >= -0.5 && panel.right <= 390.5,
        `${step}: the preferences drawer hangs off screen: ${JSON.stringify(panel)}`,
      );
      assert.deepEqual(
        panel.clipped,
        [],
        `${step}: preference labels are ellipsised: ${JSON.stringify(panel.clipped)}`,
      );

      await drawer.getByText(step, { exact: true }).click();
      await page.waitForFunction((value) => document.documentElement.style.zoom === value, zoom);
      await page.keyboard.press('Escape');
      await drawer.waitFor({ state: 'hidden' });
      await page.waitForTimeout(250);

      const measured = await geometry();
      assert.ok(
        measured.headerHeight / 844 <= 0.25,
        `${step}: the header takes ${Math.round((measured.headerHeight / 844) * 100)}% of the phone viewport: ${JSON.stringify(measured)}`,
      );
      assert.deepEqual(
        measured.outside,
        [],
        `${step}: header controls leave the viewport: ${JSON.stringify(measured.outside)}`,
      );
      assert.ok(
        measured.overflow <= 0,
        `${step}: the page gains horizontal overflow: ${JSON.stringify(measured)}`,
      );
    }
  } finally {
    await context.close();
    await browser.close();
  }
});
