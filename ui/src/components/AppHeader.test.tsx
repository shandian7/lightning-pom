// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppHeader } from './AppHeader';

afterEach(cleanup);

const HEADER = {
  mode: 'light' as const,
  onToggleTheme: () => {},
  locale: 'zh' as const,
  onSetLocale: () => {},
  textScale: 1 as const,
  onSetTextScale: () => {},
};

describe('the console header', () => {
  it('names the console and offers all three preferences', () => {
    render(<AppHeader {...HEADER} />);

    expect(screen.getByText('LightningPom 控制台')).toBeTruthy();
    expect(screen.getByText('中文')).toBeTruthy();
    expect(screen.getByText('English')).toBeTruthy();
    expect(screen.getByText('亮')).toBeTruthy();
    expect(screen.getByText('暗')).toBeTruthy();
    // The four text-size steps are labelled with their actual zoom ratio.
    for (const label of ['100%', '125%', '150%', '200%']) {
      expect(screen.getByText(label)).toBeTruthy();
    }
  });

  it('reports the chosen language as a locale, not as the label it was clicked by', async () => {
    const onSetLocale = vi.fn();
    const user = userEvent.setup();
    render(<AppHeader {...HEADER} onSetLocale={onSetLocale} />);

    await user.click(screen.getByText('English'));

    expect(onSetLocale).toHaveBeenCalledWith('en');
  });

  it('asks for a theme toggle when the other mode is picked', async () => {
    const onToggleTheme = vi.fn();
    const user = userEvent.setup();
    render(<AppHeader {...HEADER} onToggleTheme={onToggleTheme} />);

    await user.click(screen.getByText('暗'));

    expect(onToggleTheme).toHaveBeenCalledTimes(1);
  });

  it('reports a text-size choice as a numeric scale, not as its percent label', async () => {
    const onSetTextScale = vi.fn();
    const user = userEvent.setup();
    render(<AppHeader {...HEADER} onSetTextScale={onSetTextScale} />);

    await user.click(screen.getByText('200%'));

    expect(onSetTextScale).toHaveBeenCalledWith(2);
  });

  it('leaves navigation to the menu: the header carries preferences only', () => {
    render(<AppHeader {...HEADER} />);

    // Every screen including upgrades is reached from the console menu; a second door in the header would
    // make the operator wonder which one counts.
    expect(screen.queryByRole('link')).toBeNull();
  });

  it('moves the three preferences into a drawer when the effective width is below 768px', async () => {
    const original = window.innerWidth;
    Object.defineProperty(window, 'innerWidth', { value: 390, configurable: true });
    const onSetLocale = vi.fn();
    const onToggleTheme = vi.fn();
    const onSetTextScale = vi.fn();
    const user = userEvent.setup();
    try {
      render(
        <AppHeader
          {...HEADER}
          onSetLocale={onSetLocale}
          onToggleTheme={onToggleTheme}
          onSetTextScale={onSetTextScale}
        />,
      );

      // The inline groups are gone: at 390px (or a smaller effective width under root zoom) they would
      // wrap the sticky header into rows taller than the screen.
      expect(screen.queryByText('200%')).toBeNull();
      await user.click(screen.getByRole('button', { name: '偏好' }));

      const drawer = await screen.findByRole('dialog');
      expect(drawer.textContent).toContain('200%');
      await user.click(screen.getByText('200%'));
      await user.click(screen.getByText('English'));
      await user.click(screen.getByText('暗'));

      expect(onSetTextScale).toHaveBeenCalledWith(2);
      expect(onSetLocale).toHaveBeenCalledWith('en');
      expect(onToggleTheme).toHaveBeenCalledTimes(1);
    } finally {
      Object.defineProperty(window, 'innerWidth', { value: original, configurable: true });
    }
  });
});
