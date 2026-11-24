import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ConsoleMenu } from './ConsoleMenu';

afterEach(cleanup);

describe('the console menu', () => {
  it('lists every screen by its catalogue name', () => {
    render(<ConsoleMenu selected="agents" onSelect={() => {}} />);

    for (const label of [
      '首页',
      '机器',
      '资产',
      '脚本库',
      '构建',
      '镜像仓库',
      '告警',
      '审计与运维',
      '租户与成员',
      '系统',
      '我的账号',
    ]) {
      expect(screen.getByText(label)).toBeTruthy();
    }
  });

  it('reports the picked screen as its tab, not as its label', async () => {
    const onSelect = vi.fn();
    const user = userEvent.setup();
    render(<ConsoleMenu selected="agents" onSelect={onSelect} />);

    await user.click(screen.getByText('审计与运维'));

    expect(onSelect).toHaveBeenCalledWith('audit');
  });
});
