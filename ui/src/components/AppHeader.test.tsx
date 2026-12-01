import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppHeader } from './AppHeader';

afterEach(cleanup);

describe('the console header', () => {
  it('names the console and offers both preferences', () => {
    render(<AppHeader mode="light" onToggleTheme={() => {}} locale="zh" onSetLocale={() => {}} />);

    expect(screen.getByText('LightningPom 控制台')).toBeTruthy();
    expect(screen.getByText('中文')).toBeTruthy();
    expect(screen.getByText('English')).toBeTruthy();
    expect(screen.getByText('亮')).toBeTruthy();
    expect(screen.getByText('暗')).toBeTruthy();
  });

  it('reports the chosen language as a locale, not as the label it was clicked by', async () => {
    const onSetLocale = vi.fn();
    const user = userEvent.setup();
    render(
      <AppHeader mode="light" onToggleTheme={() => {}} locale="zh" onSetLocale={onSetLocale} />,
    );

    await user.click(screen.getByText('English'));

    expect(onSetLocale).toHaveBeenCalledWith('en');
  });

  it('asks for a theme toggle when the other mode is picked', async () => {
    const onToggleTheme = vi.fn();
    const user = userEvent.setup();
    render(
      <AppHeader mode="light" onToggleTheme={onToggleTheme} locale="zh" onSetLocale={() => {}} />,
    );

    await user.click(screen.getByText('暗'));

    expect(onToggleTheme).toHaveBeenCalledTimes(1);
  });

  it('leaves navigation to the menu: the header carries preferences only', () => {
    render(
      <AppHeader mode="light" onToggleTheme={() => {}} locale="zh" onSetLocale={() => {}} />,
    );

    // Every screen including upgrades is reached from the console menu; a second door in the header would
    // make the operator wonder which one counts.
    expect(screen.queryByRole('link')).toBeNull();
  });
});
