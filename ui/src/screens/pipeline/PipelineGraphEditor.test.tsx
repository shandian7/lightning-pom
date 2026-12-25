// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { useState } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { PipelineStageWrite } from '../../api/api';
import { PipelineGraphEditor, type EditorTemplateOption } from './PipelineGraphEditor';

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function stage(
  stageKey: string,
  dependsOn: PipelineStageWrite['dependsOn'] = [],
): PipelineStageWrite {
  return { stageKey, kind: 'BUILD', positionIndex: 0, config: {}, dependsOn };
}

function Harness() {
  const [stages, setStages] = useState<PipelineStageWrite[]>([
    stage('build'),
    stage('test', [{ stageKey: 'build' }]),
  ]);
  return <PipelineGraphEditor stages={stages} onChange={setStages} onInspect={() => {}} />;
}

describe('pipeline graph editor', () => {
  it('connects stages through graph ports with a SUCCESS condition', () => {
    const onChange = vi.fn();
    const { container } = render(
      <PipelineGraphEditor
        stages={[stage('build'), stage('test')]}
        onChange={onChange}
        onInspect={() => {}}
      />,
    );
    const ports = container.querySelectorAll('[data-graph-port]');
    const output = ports.item(1);
    const input = ports.item(2);
    if (!output || !input) throw new Error('graph ports were not rendered');
    fireEvent.pointerDown(output);
    fireEvent.pointerDown(input);
    expect(onChange).toHaveBeenCalledWith([
      stage('build'),
      stage('test', [{ stageKey: 'build', when: 'SUCCESS' }]),
    ]);
  });

  it('coalesces pointer moves into one animation frame', () => {
    let frame: FrameRequestCallback | null = null;
    const request = vi.fn((callback: FrameRequestCallback) => {
      frame = callback;
      return 1;
    });
    vi.stubGlobal('requestAnimationFrame', request);
    vi.stubGlobal('cancelAnimationFrame', vi.fn());
    const { container } = render(
      <PipelineGraphEditor
        stages={[stage('build'), stage('test')]}
        onChange={() => {}}
        onInspect={() => {}}
      />,
    );
    const svg = container.querySelector('.pipeline-graph-svg');
    if (svg === null) throw new Error('missing graph svg');

    fireEvent.pointerDown(screen.getByRole('button', { name: 'build, BUILD' }), {
      button: 0,
      pointerId: 1,
      clientX: 0,
      clientY: 0,
    });
    fireEvent.pointerMove(svg, { clientX: 10, clientY: 10 });
    fireEvent.pointerMove(svg, { clientX: 20, clientY: 20 });
    expect(request).toHaveBeenCalledTimes(1);

    act(() => {
      frame?.(0);
    });
    fireEvent.pointerUp(svg, { pointerId: 1 });
  });

  it('edits the condition of a selected edge', () => {
    const stages = [stage('build'), stage('test', [{ stageKey: 'build', when: 'SUCCESS' }])];
    const onChange = vi.fn();
    render(<PipelineGraphEditor stages={stages} onChange={onChange} onInspect={() => {}} />);
    fireEvent.pointerDown(screen.getByRole('button', { name: 'build->test SUCCESS' }));
    fireEvent.mouseDown(screen.getByRole('combobox'));
    fireEvent.click(screen.getByText('任意终态'));
    expect(onChange).toHaveBeenCalledTimes(1);
    const updated = onChange.mock.calls[0]?.[0] as PipelineStageWrite[];
    expect(updated[1]?.dependsOn).toEqual([{ stageKey: 'build', when: 'ANY_TERMINAL' }]);
  });

  it('edits a custom edge condition expression', () => {
    const stages = [
      stage('build'),
      stage('test', [{ stageKey: 'build', when: `\${build.outputs.ok}` }]),
    ];
    const onChange = vi.fn();
    render(<PipelineGraphEditor stages={stages} onChange={onChange} onInspect={() => {}} />);
    const marker = `build->test \${build.outputs.ok}`;
    fireEvent.pointerDown(screen.getByRole('button', { name: marker }));
    const input = screen.getByPlaceholderText(`\${upstream.outputs.ok}`);
    fireEvent.change(input, { target: { value: `\${build.outputs.ready}` } });
    const updated = onChange.mock.calls[0]?.[0] as PipelineStageWrite[];
    expect(updated[1]?.dependsOn).toEqual([{ stageKey: 'build', when: `\${build.outputs.ready}` }]);
  });

  it('deletes the selected edge', () => {
    const stages = [stage('build'), stage('test', [{ stageKey: 'build', when: 'SUCCESS' }])];
    const onChange = vi.fn();
    render(<PipelineGraphEditor stages={stages} onChange={onChange} onInspect={() => {}} />);
    fireEvent.pointerDown(screen.getByRole('button', { name: 'build->test SUCCESS' }));
    fireEvent.click(screen.getByRole('button', { name: /删\s*除\s*连\s*线/ }));
    const updated = onChange.mock.calls[0]?.[0] as PipelineStageWrite[];
    expect(updated[1]?.dependsOn).toEqual([]);
  });

  it('copies and pastes a selected subgraph with fresh keys', () => {
    render(<Harness />);
    fireEvent.pointerDown(screen.getByRole('button', { name: 'build, BUILD' }));
    fireEvent.pointerDown(screen.getByRole('button', { name: 'test, BUILD' }), { shiftKey: true });
    fireEvent.click(screen.getByRole('button', { name: /复\s*制/ }));
    fireEvent.click(screen.getByRole('button', { name: /粘\s*贴/ }));
    expect(screen.getByRole('button', { name: 'build-2, BUILD' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'test-2, BUILD' })).toBeTruthy();
  });

  it('exposes graph nodes as a group with pressed selection state and keyboard activation', () => {
    const onInspect = vi.fn();
    const { container } = render(
      <PipelineGraphEditor
        stages={[stage('build'), stage('test')]}
        onChange={() => {}}
        onInspect={onInspect}
      />,
    );
    const svg = container.querySelector('.pipeline-graph-svg');
    expect(svg?.getAttribute('role')).toBe('group');
    const node = screen.getByRole('button', { name: 'build, BUILD' });
    expect(node.getAttribute('aria-pressed')).toBe('false');
    expect(node.tabIndex).toBe(0);
    fireEvent.keyDown(node, { key: 'Enter' });
    expect(node.getAttribute('aria-pressed')).toBe('true');
    expect(onInspect).toHaveBeenCalledWith('build');
    expect(svg?.querySelector('[role="img"]')).toBeNull();
  });

  it('shows dependency validation problems', () => {
    render(
      <PipelineGraphEditor
        stages={[stage('test', [{ stageKey: 'missing' }])]}
        onChange={() => {}}
        onInspect={() => {}}
      />,
    );
    expect(screen.getByText('test 依赖的阶段「missing」不在图中。')).toBeTruthy();
  });

  it('inserts a template subgraph with fresh keys', async () => {
    const onChange = vi.fn();
    const templates: EditorTemplateOption[] = [{ id: 'tpl-1', name: '构建+通知' }];
    render(
      <PipelineGraphEditor
        stages={[stage('build')]}
        onChange={onChange}
        onInspect={() => {}}
        templates={templates}
        onLoadTemplateStages={async () => [
          stage('tpl-build'),
          stage('tpl-notify', [{ stageKey: 'tpl-build' }]),
        ]}
      />,
    );
    fireEvent.mouseDown(screen.getByRole('combobox'));
    fireEvent.click(screen.getByText('构建+通知'));
    fireEvent.click(screen.getByRole('button', { name: /插入/ }));
    await vi.waitFor(() => {
      expect(onChange).toHaveBeenCalledTimes(1);
    });
    const inserted = onChange.mock.calls[0]?.[0] as PipelineStageWrite[];
    expect(inserted.map((row) => row.stageKey)).toEqual(['build', 'tpl-build-2', 'tpl-notify-2']);
    expect(inserted[2]?.dependsOn).toEqual([{ stageKey: 'tpl-build-2' }]);
  });
});
