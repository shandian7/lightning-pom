// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

// Frontend-side regression for the generated contract module (F2). The Java gate checks that the module
// matches what the control plane declares; this checks the part the frontend owns - that the module still
// has the shape the api/ layer imports, with no holes a hand edit or a bad generation could leave behind.
// It runs in Node with no build step so it can guard the file before tsc/biome ever see it.

import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const FILE = fileURLToPath(new URL('../src/api/api-contract.generated.ts', import.meta.url));
const source = readFileSync(FILE, 'utf8');

const failures = [];
const check = (ok, message) => {
  if (!ok) failures.push(message);
};

const EXPORTS = [
  'API_ROUTES',
  'API_ERROR_CODES',
  'API_ANSWER_CODES',
  'API_REQUEST_FIELDS',
  'API_RECORD_FIELDS',
  'API_RECORD_TYPES',
];
for (const name of EXPORTS) {
  check(source.includes(`export const ${name} =`), `missing export ${name}`);
}

// Floors mirror UiContractFreshnessTest: a count that falls means the measuring ruler broke, not that the
// backend shed routes. Keep them in step with that test when the surface legitimately grows again.
const countEntries = (name) => {
  const start = source.indexOf(`export const ${name} = [`);
  if (start < 0) return 0;
  const end = source.indexOf('\n] as const', start);
  if (end < 0) return 0;
  const body = source.slice(start, end);
  return [...body.matchAll(/^\s+'/gm)].length;
};
const routes = countEntries('API_ROUTES');
const errors = countEntries('API_ERROR_CODES');
const answers = countEntries('API_ANSWER_CODES');
check(routes >= 30, `API_ROUTES has ${routes} entries, below the floor of 30`);
check(errors >= 10, `API_ERROR_CODES has ${errors} entries, below the floor of 10`);
check(answers >= 14, `API_ANSWER_CODES has ${answers} entries, below the floor of 14`);

check(!/\bTODO\b|\bFIXME\b|__PLACEHOLDER__/.test(source), 'the generated contract contains a placeholder');
check(source.includes('as const satisfies'), 'the generated contract lost its satisfies type assertions');

if (failures.length > 0) {
  console.error('check:contract failed:');
  for (const failure of failures) console.error(`  - ${failure}`);
  console.error('Regenerate with the command in the module header, then rebuild the frontend slot.');
  process.exit(1);
}
console.log(`check:contract ok (routes=${routes}, errors=${errors}, answers=${answers})`);
