// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { existsSync } from 'node:fs';

/** Chrome/Chromium executables this repo already recognises for its browser gates, in priority order. */
export function chromeCandidates(env = process.env) {
  return [
    env.LIGHTNINGPOM_E2E_CHROME,
    env.CHROME_PATH,
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
    '/Applications/Chromium.app/Contents/MacOS/Chromium',
    '/usr/bin/google-chrome',
    '/usr/bin/google-chrome-stable',
    '/usr/bin/chromium',
    '/usr/bin/chromium-browser',
    'C:/Program Files/Google/Chrome/Application/chrome.exe',
    'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe',
  ].filter((candidate) => typeof candidate === 'string' && candidate !== '');
}

/** Absolute path to a local Chrome binary, or null when the host has none. */
export function findChromeExecutable(env = process.env) {
  return chromeCandidates(env).find((candidate) => existsSync(candidate)) ?? null;
}
