// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, describe, expect, it, vi } from 'vitest';
import { prefersReducedMotion, scrollElementIntoView, scrollToTop } from './scroll';

afterEach(() => {
  vi.restoreAllMocks();
});

describe('reduced-motion aware scrolling', () => {
  it('uses instant movement when the operator asked for reduced motion', () => {
    vi.spyOn(window, 'matchMedia').mockReturnValue({
      matches: true,
      media: '(prefers-reduced-motion: reduce)',
    } as MediaQueryList);
    const top = vi.fn();
    vi.spyOn(window, 'scrollTo').mockImplementation(top as typeof window.scrollTo);

    expect(prefersReducedMotion()).toBe(true);
    scrollToTop();
    expect(top).toHaveBeenCalledWith({ top: 0, behavior: 'auto' });
  });

  it('keeps smooth scrolling as the default preference', () => {
    vi.spyOn(window, 'matchMedia').mockReturnValue({
      matches: false,
      media: '(prefers-reduced-motion: reduce)',
    } as MediaQueryList);
    const intoView = vi.fn();
    const element = { scrollIntoView: intoView } as unknown as Element;

    scrollElementIntoView(element);
    expect(intoView).toHaveBeenCalledWith({ block: 'nearest', behavior: 'smooth' });
  });

  it('passes an explicit block and animation through for operators without reduced motion', () => {
    vi.spyOn(window, 'matchMedia').mockReturnValue({
      matches: false,
      media: '(prefers-reduced-motion: reduce)',
    } as MediaQueryList);
    const intoView = vi.fn();
    const element = { scrollIntoView: intoView } as unknown as Element;

    scrollElementIntoView(element, { block: 'center', behavior: 'smooth' });
    expect(intoView).toHaveBeenCalledWith({ block: 'center', behavior: 'smooth' });
  });

  it('replaces an animated request with an instant jump under reduced motion', () => {
    vi.spyOn(window, 'matchMedia').mockReturnValue({
      matches: true,
      media: '(prefers-reduced-motion: reduce)',
    } as MediaQueryList);
    const intoView = vi.fn();
    const element = { scrollIntoView: intoView } as unknown as Element;

    scrollElementIntoView(element, { block: 'center', behavior: 'smooth' });
    expect(intoView).toHaveBeenCalledWith({ block: 'center', behavior: 'auto' });
  });
});
