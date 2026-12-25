// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { existsSync } from 'node:fs';
import { chromium } from 'playwright-core';

/**
 * Shared plumbing for the browser tests. The console gate launches its own headless Chrome, so the
 * four Java gates still need no browser; a manual `pnpm e2e` may either attach to a Chrome an
 * operator already started over CDP or let this module start one.
 *
 * `LIGHTNINGPOM_E2E_REQUIRED=1` is the gate's promise: missing prerequisites fail instead of skipping.
 * Without it a developer without Chrome or credentials gets a visible skip, not a green suite.
 */
export const BASE = process.env.LIGHTNINGPOM_E2E_BASE ?? 'http://127.0.0.1:18081';
export const REQUIRED = process.env.LIGHTNINGPOM_E2E_REQUIRED === '1';

const CDP = process.env.LIGHTNINGPOM_E2E_CDP;
const CDP_URL = CDP === undefined ? 'http://127.0.0.1:9222' : CDP;

function chromeCandidates() {
  return [
    process.env.LIGHTNINGPOM_E2E_CHROME,
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
    '/Applications/Chromium.app/Contents/MacOS/Chromium',
    '/usr/bin/google-chrome',
    '/usr/bin/google-chrome-stable',
    '/usr/bin/chromium',
    '/usr/bin/chromium-browser',
    'C:/Program Files/Google/Chrome/Application/chrome.exe',
    'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe',
  ].filter((candidate) => candidate !== undefined && candidate !== '');
}

/**
 * A browser to drive: the operator's Chrome over CDP when one is listening, otherwise a headless
 * Chrome this module starts and closes. Returns null only when the caller may skip (manual runs).
 */
export async function openBrowser(t) {
  if (CDP_URL !== '') {
    try {
      return await chromium.connectOverCDP(CDP_URL, { timeout: 1500 });
    } catch {
      // No operator Chrome on that endpoint; fall through to a headless launch.
    }
  }

  const executablePath = chromeCandidates().find((candidate) => existsSync(candidate));
  if (executablePath !== undefined) {
    try {
      return await chromium.launch({
        executablePath,
        headless: true,
        args: ['--no-sandbox'],
      });
    } catch (error) {
      if (REQUIRED) {
        throw new Error(`Chrome at ${executablePath} would not start: ${error}`);
      }
      t.skip(`Chrome at ${executablePath} would not start: ${error}`);
      return null;
    }
  }

  const reason = `no Chrome is listening at ${CDP_URL || '(disabled)'} and none was found on this machine`;
  if (REQUIRED) {
    throw new Error(
      `${reason}; set LIGHTNINGPOM_E2E_CHROME to a Chrome binary for the console gate`,
    );
  }
  t.skip(reason);
  return null;
}

/**
 * A clean cookie jar and localStorage, and a window the console is designed for. A viewport argument
 * exists for the responsive cases: the console's own breakpoints (768/992) are product behaviour now,
 * and only a real viewport makes the browser's breakpoint observer report them. `pseudo` turns on the
 * front end's layout lens before any app script runs, so the case sees the stretched catalog rather
 * than a language switch it would have to perform itself.
 */
export async function freshContext(browser, viewport = { width: 1280, height: 800 }, options = {}) {
  const context = await browser.newContext({ viewport });
  if (options.pseudo) {
    await context.addInitScript(() => {
      window.localStorage.setItem('lightningpom-pseudo', '1');
    });
  }
  return context;
}

/**
 * Reads required environment variables. The gate fails when one is absent; a manual run skips and
 * prints which names it wanted, because a skipped e2e is visible rather than green.
 */
export function requireEnv(t, names, message) {
  const missing = names.filter((name) => {
    const value = process.env[name];
    return value === undefined || value === '';
  });
  if (missing.length === 0) {
    return true;
  }
  if (REQUIRED) {
    throw new Error(`${message}; missing ${missing.join(', ')}`);
  }
  t.skip(`${message}; set ${missing.join(', ')}`);
  return false;
}
