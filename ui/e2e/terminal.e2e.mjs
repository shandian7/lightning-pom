// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { test } from 'node:test';
import { BASE, freshContext, openBrowser, requireEnv } from './support.mjs';

/**
 * The one browser case that needs a host of its own: an SSH server the control plane may connect to.
 * It stays outside console.e2e.mjs and outside the default gate, because no build machine is
 * promised an SSH host; `pnpm e2e` still runs it when the five variables below are set.
 */
test('a terminal opens on a real SSH server and echoes what is typed', async (t) => {
  if (
    !requireEnv(
      t,
      [
        'LIGHTNINGPOM_E2E_LOGIN',
        'LIGHTNINGPOM_E2E_PASSWORD',
        'LIGHTNINGPOM_E2E_SSH_HOST',
        'LIGHTNINGPOM_E2E_SSH_PORT',
        'LIGHTNINGPOM_E2E_SSH_USER',
        'LIGHTNINGPOM_E2E_SSH_PASSWORD',
      ],
      'the terminal case needs an operator login and an SSH target',
    )
  ) {
    return;
  }
  const sshHost = process.env.LIGHTNINGPOM_E2E_SSH_HOST;
  const sshPort = process.env.LIGHTNINGPOM_E2E_SSH_PORT;
  const sshUser = process.env.LIGHTNINGPOM_E2E_SSH_USER;
  const sshPassword = process.env.LIGHTNINGPOM_E2E_SSH_PASSWORD;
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
    await page.getByRole('button', { name: /进入控制台/ }).click();
    await page.locator('li.ant-menu-item').filter({ hasText: '资产' }).first().click();

    const name = `e2e-terminal-${Date.now()}`;
    await page.getByRole('button', { name: '新建资产' }).click();
    const drawer = page.locator('.ant-drawer');
    await drawer.locator('#name').fill(name);
    await drawer.locator('#host').fill(sshHost);
    await drawer.locator('#port').fill(sshPort);
    await drawer.locator('#username').fill(sshUser);
    await drawer.locator('#password').fill(sshPassword);
    await page.getByRole('button', { name: /保\s*存/ }).click();

    const row = page.locator('tr', { hasText: name });
    await row.waitFor();
    // The row opens the detail view; host-key probing and the terminal live on its tabs now.
    await row.getByRole('button', { name: /详\s*情/ }).click();
    await page.getByRole('button', { name: /探\s*测/ }).click();
    await page.getByText('已钉住主机指纹', { exact: false }).waitFor();

    await page.getByRole('tab', { name: '终端' }).click();
    await page.getByText('已连接', { exact: true }).waitFor();
    await page.locator('.xterm-rows').waitFor();
    await page.locator('.xterm').click();
    await page.keyboard.type('echo e2e-terminal-hello');
    await page.keyboard.press('Enter');
    await page.waitForFunction(() =>
      (document.querySelector('.xterm-rows')?.textContent ?? '').includes('e2e-terminal-hello'),
    );

    // Leave the server as the test found it: the delete action lives on the connection card now.
    await page.getByRole('tab', { name: '连接与主机键' }).click();
    await page.getByRole('button', { name: /删\s*除/ }).click();
    await page
      .getByRole('button', { name: /删\s*除/ })
      .last()
      .click();
    // Deleting the asset returns the detail view to the list on its own.
    await page.waitForURL(/#\/assets$/);
    await row.waitFor({ state: 'detached' });

    await page.locator('.lp-me-trigger').first().click();
    await page
      .getByRole('menuitem')
      .filter({ hasText: /退\s*出/ })
      .click();
    await page.locator('input[autocomplete="username"]').waitFor({ state: 'visible' });
  } finally {
    await context.close();
    await browser.close();
  }
});
