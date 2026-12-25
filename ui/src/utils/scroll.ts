// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/** The one place that decides whether programmatic movement is animated. */
export function prefersReducedMotion(): boolean {
  return (
    typeof window.matchMedia === 'function' &&
    window.matchMedia('(prefers-reduced-motion: reduce)').matches
  );
}

export function scrollToTop(): void {
  window.scrollTo({ top: 0, behavior: prefersReducedMotion() ? 'auto' : 'smooth' });
}

export function scrollElementIntoView(
  element: Element | null,
  options?: { block?: ScrollLogicalPosition; behavior?: ScrollBehavior },
): void {
  element?.scrollIntoView({
    block: options?.block ?? 'nearest',
    behavior: prefersReducedMotion() ? 'auto' : (options?.behavior ?? 'smooth'),
  });
}
