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
      'AI 助手',
      'MCP 接入',
      '运维知识库',
      'Agent 节点',
      'SSH 资产',
      '告警中心',
      '脚本库',
      '构建任务',
      '流水线',
      '镜像仓库',
      '审计与运维',
      '租户与成员',
      '系统设置',
      '升级中心',
    ]) {
      expect(screen.getByText(label)).toBeTruthy();
    }
    for (const group of ['节点与监控', 'AI 能力', '构建与发布', '系统管理']) {
      expect(screen.getByText(group)).toBeTruthy();
    }
  });

  it('drops a group whose screens this session may not open', () => {
    render(<ConsoleMenu selected="home" onSelect={() => {}} visible={(tab) => tab !== 'alerts'} />);

    expect(screen.queryByText('告警中心')).toBeNull();
    // The other groups keep their members, so they keep their titles.
    expect(screen.getByText('节点与监控')).toBeTruthy();
  });

  it('reports the picked screen as its tab, not as its label', async () => {
    const onSelect = vi.fn();
    const user = userEvent.setup();
    render(<ConsoleMenu selected="agents" onSelect={onSelect} />);

    await user.click(screen.getByText('审计与运维'));

    expect(onSelect).toHaveBeenCalledWith('audit');
  });
});
