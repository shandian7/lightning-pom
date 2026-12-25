// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, describe, expect, it } from 'vitest';
import { setLocale } from '../i18n/i18n';
import { formatDuration, formatDurationSeconds, when, whenDate, whenShort } from './time';

afterEach(() => setLocale('zh'));

describe('time formatting', () => {
  it('keeps the empty reading explicit', () => {
    expect(when(null)).toBe('—');
    expect(whenShort(null)).toBe('—');
    expect(whenDate(null)).toBe('—');
  });

  it('keeps the day of a date-only reading without a clock time', () => {
    const instant = Date.parse('2026-11-30T08:00:00Z');
    const day = whenDate(instant);
    expect(day).toContain('2026');
    expect(day).not.toMatch(/\d{1,2}:\d{2}/);
  });

  it('formats the same instant in full and short styles', () => {
    const instant = Date.parse('2026-11-30T08:00:00Z');
    expect(when(instant)).toContain('2026');
    expect(whenShort(instant)).toContain('2026');
  });

  it('uses the active locale for a newly seen formatter key', () => {
    const instant = Date.parse('2026-11-30T08:00:00Z');
    setLocale('zh');
    const chinese = when(instant);
    setLocale('en');
    expect(when(instant)).not.toBe(chinese);
  });
});

describe('duration formatting', () => {
  it('keeps sub-second readings out of a misleading zero', () => {
    expect(formatDuration(400)).toBe('400 毫秒');
    expect(formatDurationSeconds(0.4)).toBe('400 毫秒');
  });

  it('drops the zero fields so an exact hour stays short', () => {
    expect(formatDuration(3_600_000)).toBe('1 小时');
    expect(formatDuration(5_400_000)).toBe('1 小时 30 分钟');
    expect(formatDuration(300_000)).toBe('5 分钟');
    expect(formatDuration(330_000)).toBe('5 分钟 30 秒');
    expect(formatDuration(45_000)).toBe('45 秒');
  });

  it('reads the same duration in English units', () => {
    setLocale('en');
    expect(formatDuration(5_400_000)).toBe('1h 30min');
    expect(formatDuration(400)).toBe('400ms');
  });

  it('keeps the empty reading explicit', () => {
    expect(formatDuration(Number.NaN)).toBe('—');
    expect(formatDuration(-1)).toBe('—');
  });
});
