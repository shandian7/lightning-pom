// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen } from '@testing-library/react';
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

  it('puts delivery and release ahead of the AI capability group', () => {
    render(<ConsoleMenu selected="home" onSelect={() => {}} />);
    const delivery = screen.getByText('构建与发布').closest('button');
    const ai = screen.getByText('AI 能力').closest('button');
    expect(delivery).toBeTruthy();
    expect(ai).toBeTruthy();
    if (!delivery || !ai) {
      throw new Error('both group heads are rendered');
    }
    expect(delivery.compareDocumentPosition(ai) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it('folds a section when its head is pressed and restores it on the next press', async () => {
    const user = userEvent.setup();
    render(<ConsoleMenu selected="home" onSelect={() => {}} />);
    const head = screen.getByRole('menuitem', { name: '节点与监控' });
    expect(head.getAttribute('aria-expanded')).toBe('true');

    await user.click(head);
    expect(screen.queryByText('Agent 节点')).toBeNull();
    expect(head.getAttribute('aria-expanded')).toBe('false');

    await user.click(head);
    expect(await screen.findByText('Agent 节点')).toBeTruthy();
    expect(head.getAttribute('aria-expanded')).toBe('true');
  });

  it('keeps its internal fold key out of the DOM', () => {
    const error = vi.spyOn(console, 'error').mockImplementation(() => {});
    try {
      render(<ConsoleMenu selected="home" onSelect={() => {}} />);
      const warned = error.mock.calls.some((call) =>
        call.some((part) => String(part).includes('groupKey')),
      );
      expect(warned).toBe(false);
      expect(document.querySelector('li[groupkey]')).toBeNull();
      expect(document.querySelector('.ant-menu-item-group-title')).toBeTruthy();
    } finally {
      error.mockRestore();
    }
  });

  it('fades only the edges that still scroll further', () => {
    render(<ConsoleMenu selected="home" onSelect={() => {}} />);
    const nav = document.querySelector('.lp-nav') as HTMLElement;
    // jsdom does not lay out, so the metrics the fades read are stubbed onto the node.
    Object.defineProperty(nav, 'scrollHeight', { value: 400, configurable: true });
    Object.defineProperty(nav, 'clientHeight', { value: 200, configurable: true });
    Object.defineProperty(nav, 'scrollTop', { value: 100, configurable: true });
    fireEvent.scroll(nav);
    expect(nav.className).toContain('lp-nav--top');
    expect(nav.className).toContain('lp-nav--bottom');

    Object.defineProperty(nav, 'scrollTop', { value: 200, configurable: true });
    fireEvent.scroll(nav);
    expect(nav.className).toContain('lp-nav--top');
    expect(nav.className).not.toContain('lp-nav--bottom');
  });
});
