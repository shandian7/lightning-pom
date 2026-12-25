// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { localeTag } from '../i18n/i18n';

const FORMATTERS = new Map<string, Intl.DateTimeFormat>();

function formatter(locale: string, style: 'medium' | 'short' | 'date'): Intl.DateTimeFormat {
  const key = `${locale}|${style}`;
  let cached = FORMATTERS.get(key);
  if (cached === undefined) {
    cached =
      style === 'date'
        ? new Intl.DateTimeFormat(locale, { dateStyle: 'medium' })
        : new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeStyle: style });
    FORMATTERS.set(key, cached);
  }
  return cached;
}

function format(value: string | number | null, style: 'medium' | 'short' | 'date'): string {
  if (value === null) {
    return '—';
  }
  return formatter(localeTag(), style).format(new Date(value));
}

/** Server-generated instants (epoch millis), read in the browser's zone. Absolute, because a console is audited by time. */
export function when(value: string | number | null): string {
  return format(value, 'medium');
}

/** The same instant without the seconds field - the read stamps that ride along with card headers on narrow
 * screens, where the second hand is noise rather than signal and the shorter text keeps the header row whole.
 * A separate function, because table columns hand `when` straight to `render` and a second parameter there
 * would collide with the row argument.
 */
export function whenShort(value: string | number | null): string {
  return format(value, 'short');
}

/**
 * The day only: a list cell or a per-day bucket, where the clock time is noise. Shares the formatter cache
 * with `when`, so a table rendering one date per row does not construct an Intl instance per row.
 */
export function whenDate(value: string | number | null): string {
  return format(value, 'date');
}

const DURATION_UNITS = {
  zh: { milli: '毫秒', second: '秒', minute: '分钟', hour: '小时' },
  en: { milli: 'ms', second: 's', minute: 'min', hour: 'h' },
} as const;

function durationUnits(): (typeof DURATION_UNITS)['zh'] | (typeof DURATION_UNITS)['en'] {
  return localeTag().startsWith('zh') ? DURATION_UNITS.zh : DURATION_UNITS.en;
}

/**
 * A length of time as a person reads it - "1 小时 20 分钟", "5 分钟 30 秒", "400 毫秒" - for the places a
 * raw millisecond count is unreadable: queue TTLs, stage timeouts, wait columns. Zero fields are dropped,
 * so an hour exactly stays short; sub-second durations keep their milliseconds instead of rounding to a
 * misleading "0 秒".
 */
export function formatDuration(millis: number): string {
  if (!Number.isFinite(millis) || millis < 0) {
    return '—';
  }
  const zh = localeTag().startsWith('zh');
  if (millis < 1000) {
    const milli = durationUnits().milli;
    return zh ? `${Math.round(millis)} ${milli}` : `${Math.round(millis)}${milli}`;
  }
  const units = durationUnits();
  const totalSeconds = Math.round(millis / 1000);
  const hours = Math.floor(totalSeconds / 3600);
  const minutes = Math.floor((totalSeconds % 3600) / 60);
  const seconds = totalSeconds % 60;
  // English reads durations compactly ("1h 30min"); Chinese keeps the spaced form, where the units are
  // words rather than suffixes.
  if (hours > 0) {
    return zh
      ? minutes > 0
        ? `${hours} ${units.hour} ${minutes} ${units.minute}`
        : `${hours} ${units.hour}`
      : minutes > 0
        ? `${hours}h ${minutes}min`
        : `${hours}h`;
  }
  if (minutes > 0) {
    return zh
      ? seconds > 0
        ? `${minutes} ${units.minute} ${seconds} ${units.second}`
        : `${minutes} ${units.minute}`
      : seconds > 0
        ? `${minutes}min ${seconds}s`
        : `${minutes}min`;
  }
  return zh ? `${seconds} ${units.second}` : `${seconds}s`;
}

/** The same reading for callers that hold seconds (TTL and timeout fields), so no component multiplies by
 *  1000 by hand and drifts from the one place the wording lives. */
export function formatDurationSeconds(seconds: number): string {
  return formatDuration(seconds * 1000);
}
