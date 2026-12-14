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
    // Reset for the next test in this worker.
    await page.getByText('100%', { exact: true }).first().click();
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
