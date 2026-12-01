import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ConsoleMenu } from './ConsoleMenu';

afterEach(cleanup);

describe('the console menu', () => {
  it('lists every screen by its catalogue name, grouped by the job it serves', () => {
    render(<ConsoleMenu selected="agents" onSelect={() => {}} />);

    for (const label of [
      '首页',
      '机器',
      '资产',
      '告警',
      '脚本库',
      '构建',
      '流水线',
      '镜像仓库',
      '审计与运维',
      '租户与成员',
      '系统',
      '升级',
      '我的账号',
    ]) {
      expect(screen.getByText(label)).toBeTruthy();
    }
    for (const group of ['机器与监控', '构建与交付', '平台与管理']) {
      expect(screen.getByText(group)).toBeTruthy();
    }
  });

  it('drops a group whose screens this session may not open', () => {
    render(
      <ConsoleMenu selected="home" onSelect={() => {}} visible={(tab) => tab !== 'alerts'} />,
    );

    expect(screen.queryByText('告警')).toBeNull();
    // The other two groups keep their members, so they keep their titles.
    expect(screen.getByText('机器与监控')).toBeTruthy();
  });

  it('reports the picked screen as its tab, not as its label', async () => {
    const onSelect = vi.fn();
    const user = userEvent.setup();
    render(<ConsoleMenu selected="agents" onSelect={onSelect} />);

    await user.click(screen.getByText('审计与运维'));

    expect(onSelect).toHaveBeenCalledWith('audit');
  });
});
