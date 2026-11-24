import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AppHeader } from './AppHeader';
import { GrantAll } from '../test/permissions';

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

  it('offers one upgrade link to a session that may use the screen, and lands on the screen itself', async () => {
    const onNavigate = vi.fn();
    const user = userEvent.setup();
    render(
      <GrantAll>
        <AppHeader
          mode="light"
          onToggleTheme={() => {}}
          locale="zh"
          onSetLocale={() => {}}
          onNavigate={onNavigate}
        />
      </GrantAll>,
    );

    await user.click(await screen.findByText('升级'));

    expect(onNavigate).toHaveBeenCalledWith('#/upgrades');
  });

  it('hides the upgrade entry from a session that may use neither section', () => {
    render(
      <AppHeader
        mode="light"
        onToggleTheme={() => {}}
        locale="zh"
        onSetLocale={() => {}}
        onNavigate={() => {}}
      />,
    );

    expect(screen.queryByText('升级')).toBeNull();
  });
});
