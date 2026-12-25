// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

export const TIMEZONES = [
  'UTC',
  'Asia/Shanghai',
  'Asia/Hong_Kong',
  'Asia/Tokyo',
  'Asia/Singapore',
  'Europe/London',
  'Europe/Berlin',
  'America/New_York',
  'America/Los_Angeles',
];

export const CRON_PRESETS = [
  { key: 'hourly', expression: '0 * * * *' },
  { key: 'daily', expression: '0 0 * * *' },
  { key: 'weekly', expression: '0 0 * * 1' },
] as const;

/** Five whitespace-separated fields, none empty - the shape every cron entry point accepts. It is a shape
 *  check, not a full calendar parse: it catches the two mistakes that actually happen (a four-field
 *  expression or a trailing space artifact) without pretending to validate ranges. */
export function cronLooksValid(expression: string): boolean {
  const parts = expression.trim().split(/\s+/);
  return parts.length === 5 && parts.every((part) => part.length > 0);
}
