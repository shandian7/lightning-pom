import { test } from 'node:test';
import assert from 'node:assert/strict';
import { AxeBuilder } from '@axe-core/playwright';
import { BASE, freshContext, openBrowser, requireEnv } from './support.mjs';

const ROUTES = [
  ['home', '#/home'],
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

    const result = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa']).analyze();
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
    await page.goto(BASE, { waitUntil: 'domcontentloaded' });
    await page.locator('input[autocomplete="username"]').fill(process.env.LIGHTNINGPOM_E2E_LOGIN);
    await page
      .locator('input[autocomplete="current-password"]')
      .fill(process.env.LIGHTNINGPOM_E2E_PASSWORD);
    await page.getByRole('button', { name: /登\s*录/ }).click();
    await page.locator('li.ant-menu-item').first().waitFor();
    await page.goto(`${BASE}/#/agents`, { waitUntil: 'domcontentloaded' });
    await page.locator('.ant-layout-content').waitFor();
    await page
      .getByRole('button', { name: /纳\s*管/ })
      .first()
      .click();
    const dialog = page.getByRole('dialog');
    await dialog.waitFor();

    const result = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa']).analyze();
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
    await page.goto(BASE, { waitUntil: 'domcontentloaded' });
    await page.locator('input[autocomplete="username"]').fill(process.env.LIGHTNINGPOM_E2E_LOGIN);
    await page
      .locator('input[autocomplete="current-password"]')
      .fill(process.env.LIGHTNINGPOM_E2E_PASSWORD);
    await page.getByRole('button', { name: /登\s*录/ }).click();
    await page.locator('li.ant-menu-item').first().waitFor();

    for (const [name, route] of ROUTES) {
      await page.goto(`${BASE}/${route}`, { waitUntil: 'domcontentloaded' });
      await page.locator('.ant-layout-content').waitFor();
      // Lazy screens and their first reads settle just after the route paints; scanning earlier would
      // measure a skeleton rather than the screen.
      await page.waitForTimeout(700);
      const result = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa']).analyze();
      const blocking = result.violations.filter(
        (violation) => violation.impact === 'serious' || violation.impact === 'critical',
      );
      assert.equal(blocking.length, 0, `${name} (${route}): ${JSON.stringify(blocking, null, 2)}`);
    }
  } finally {
    await context.close();
    await browser.close();
  }
});
