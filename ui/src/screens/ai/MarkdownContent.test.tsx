// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { MarkdownContent } from './MarkdownContent';

afterEach(cleanup);

describe('model output Markdown', () => {
  it('renders headings, inline emphasis, lists, quotes, code and tables', () => {
    const { container } = render(
      <MarkdownContent
        content={[
          '# Release notes',
          '',
          'A **bold** and *italic* sentence with `inline code`.',
          '',
          '- first',
          '- second',
          '',
          '> quoted line',
          '',
          '```ts',
          'const answer = 42;',
          '```',
          '',
          '| Name | Value |',
          '| --- | --- |',
          '| answer | 42 |',
          '',
          '---',
        ].join('\n')}
      />,
    );

    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe('Release notes');
    expect(container.querySelector('strong')?.textContent).toBe('bold');
    expect(container.querySelector('em')?.textContent).toBe('italic');
    expect(container.querySelector('code')?.textContent).toBe('inline code');
    expect(screen.getAllByRole('listitem')).toHaveLength(2);
    expect(container.querySelector('blockquote')?.textContent).toBe('quoted line');
    expect(container.querySelector('pre code')?.textContent).toBe('const answer = 42;');
    expect(screen.getByRole('table')).toBeTruthy();
    expect(container.querySelector('hr')).toBeTruthy();
  });

  it('keeps links on safe protocols and leaves raw HTML as text', () => {
    const { container } = render(
      <MarkdownContent
        content={
          '[docs](https://example.com/docs) [bad](javascript:alert(1)) <script>alert(1)</script>'
        }
      />,
    );

    const link = screen.getByRole('link', { name: 'docs' });
    expect(link.getAttribute('href')).toBe('https://example.com/docs');
    expect(link.getAttribute('rel')).toContain('noopener');
    expect(screen.queryByRole('link', { name: 'bad' })).toBeNull();
    expect(container.querySelector('script')).toBeNull();
    expect(container.textContent).toContain('<script>alert(1)</script>');
  });

  it('renders an unterminated fence while the answer is still streaming', () => {
    const { container } = render(<MarkdownContent content={'```ts\nconst answer = 42;'} />);
    expect(container.querySelector('pre code')?.textContent).toBe('const answer = 42;');
  });
});
