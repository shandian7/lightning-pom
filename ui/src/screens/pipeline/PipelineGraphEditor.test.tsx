import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { useState } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { PipelineStageWrite } from '../../api/api';
import { PipelineGraphEditor } from './PipelineGraphEditor';

afterEach(cleanup);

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
  it('connects stages through graph ports', () => {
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
      stage('test', [{ stageKey: 'build', when: 'ON_SUCCESS' }]),
    ]);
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

  it('shows dependency validation problems', () => {
    render(
      <PipelineGraphEditor
        stages={[stage('test', [{ stageKey: 'missing' }])]}
        onChange={() => {}}
        onInspect={() => {}}
      />,
    );
    expect(screen.getByText('test depends on missing stage missing')).toBeTruthy();
  });
});
