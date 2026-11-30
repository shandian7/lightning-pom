import { afterEach, describe, expect, it } from 'vitest';
import { setLocale } from '../i18n/i18n';
import { when, whenShort } from './time';

afterEach(() => setLocale('zh'));

describe('time formatting', () => {
  it('keeps the empty reading explicit', () => {
    expect(when(null)).toBe('—');
    expect(whenShort(null)).toBe('—');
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
