// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, describe, expect, it, vi } from 'vitest';
import { en } from './catalog-en';
import {
  ensureEnglishCatalog,
  pseudoText,
  resolve,
  setLocale,
  setPseudo,
  t,
  type MessageKey,
} from './i18n';

afterEach(() => {
  vi.restoreAllMocks();
  setLocale('zh');
  setPseudo(false);
  window.localStorage.clear();
});

describe('a sentence', () => {
  it('arrives as it came when it came from somewhere else', () => {
    expect(resolve({ text: 'the agent said: no such path' })).toBe('the agent said: no such path');
  });

  it('resolves one of ours through the catalog of the current language', () => {
    expect(resolve({ key: 'failure.unreachable' })).toBe('控制面没有应答，请确认它在运行');
  });

  it('substitutes the parameters a key declares, and leaves an unknown name standing', () => {
    setLocale('zh');
    expect(resolve({ key: 'failure.status', params: { status: 503 } })).toBe(
      '控制面回了 503。刷新重试；若持续出现，把时间与这个错误码交给管理员',
    );
    expect(resolve({ key: 'failure.status', params: { nosuch: 1 } })).toBe(
      '控制面回了 {status}。刷新重试；若持续出现，把时间与这个错误码交给管理员',
    );
  });
});

describe('switching language', () => {
  it('moves every keyed sentence, including one already on screen', () => {
    const before = resolve({ key: 'failure.unreachable' });
    setLocale('en');
    const after = resolve({ key: 'failure.unreachable' });

    expect(before).toBe('控制面没有应答，请确认它在运行');
    expect(after).toBe('The control plane did not answer; check that it is running');
  });

  it('falls back to the Chinese sentence rather than the key name when the English catalog has a hole', () => {
    const english = en as Partial<Record<MessageKey, string>>;
    const original = english['failure.credentials'];
    try {
      delete english['failure.credentials'];
      setLocale('en');
      expect(t('failure.credentials')).toBe('口令不对，或这个会话没有登录');
    } finally {
      if (original === undefined) {
        delete english['failure.credentials'];
      } else {
        english['failure.credentials'] = original;
      }
      setLocale('zh');
    }
  });

  it('writes the language where the browser and the document read it', () => {
    setLocale('en');
    expect(document.documentElement.lang).toBe('en');
    expect(document.title).toBe('LightningPom Console');
    expect(window.localStorage.getItem('lightningpom:v1:locale')).toBe('en');
    setLocale('zh');
    expect(document.documentElement.lang).toBe('zh-CN');
    expect(document.title).toBe('LightningPom 控制台');
  });

  it('loads the English catalog on demand and serves it once loaded', async () => {
    await ensureEnglishCatalog();
    await ensureEnglishCatalog();
    setLocale('zh');
    expect(t('failure.unreachable')).toBe('控制面没有应答，请确认它在运行');
    setLocale('en');
    expect(t('failure.unreachable')).toBe(
      'The control plane did not answer; check that it is running',
    );
    expect(document.documentElement.lang).toBe('en');
  });

  it('still publishes the language when storage refuses the write', () => {
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('storage denied', 'SecurityError');
    });
    expect(() => setLocale('en')).not.toThrow();
    expect(document.documentElement.lang).toBe('en');
    expect(resolve({ key: 'failure.unreachable' })).toBe(
      'The control plane did not answer; check that it is running',
    );
  });
});

describe('pseudo-localisation', () => {
  it('stretches a sentence by a third of itself', () => {
    expect(pseudoText('控制面没有应答')).toBe('控制面没有应答控制面');
  });

  it('stretches a link label but leaves its URL alone', () => {
    expect(pseudoText('见 [文档](https://example.com/x) 更多')).toContain(
      '[文档文](https://example.com/x)',
    );
  });

  it('applies to the catalog only while the lens is on', () => {
    setPseudo(true);
    expect(t('failure.unreachable').length).toBeGreaterThan(
      '控制面没有应答，请确认它在运行'.length,
    );
    setPseudo(false);
    expect(t('failure.unreachable')).toBe('控制面没有应答，请确认它在运行');
  });

  it('remembers the lens in localStorage like the language does', () => {
    setPseudo(true);
    expect(window.localStorage.getItem('lightningpom:v1:pseudo')).toBe('1');
    setPseudo(false);
    expect(window.localStorage.getItem('lightningpom:v1:pseudo')).toBe('0');
  });
});
