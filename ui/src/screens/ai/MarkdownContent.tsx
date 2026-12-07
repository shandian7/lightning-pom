import { useMemo, type ReactNode } from 'react';

/**
 * A small, safe Markdown renderer for model output.
 *
 * <p>Model output is untrusted. This component therefore never builds HTML strings and never uses
 * {@code dangerouslySetInnerHTML}: every block and inline span becomes a React element, so text that
 * looks like markup is rendered as text. Links are limited to http(s) and mailto; anything else stays
 * plain text.
 */
type Block =
  | { type: 'code'; lang: string; text: string }
  | { type: 'heading'; level: 1 | 2 | 3 | 4 | 5 | 6; text: string }
  | { type: 'paragraph'; text: string }
  | { type: 'quote'; text: string }
  | { type: 'list'; ordered: boolean; items: string[] }
  | { type: 'table'; headers: string[]; rows: string[][] }
  | { type: 'rule' };

const HEADINGS = { 1: 'h1', 2: 'h2', 3: 'h3', 4: 'h4', 5: 'h5', 6: 'h6' } as const;

function safeHref(value: string): string | null {
  const href = value.trim();
  return /^https?:\/\//i.test(href) || /^mailto:/i.test(href) ? href : null;
}

function renderInline(text: string, depth = 0): ReactNode[] {
  if (depth > 4) {
    return [text];
  }
  const nodes: ReactNode[] = [];
  let buffer = '';
  let index = 0;
  const flush = () => {
    if (buffer.length > 0) {
      nodes.push(buffer);
      buffer = '';
    }
  };
  const push = (node: ReactNode) => {
    flush();
    nodes.push(node);
  };

  while (index < text.length) {
    const rest = text.slice(index);
    if (text[index] === '`') {
      const end = text.indexOf('`', index + 1);
      if (end > index + 1) {
        push(
          <code key={`code-${index}`} className="lp-ai-inline-code">
            {text.slice(index + 1, end)}
          </code>,
        );
        index = end + 1;
        continue;
      }
    }
    if (rest.startsWith('**') || rest.startsWith('__')) {
      const marker = rest.slice(0, 2);
      const end = text.indexOf(marker, index + 2);
      if (end > index + 2) {
        push(
          <strong key={`strong-${index}`}>
            {renderInline(text.slice(index + 2, end), depth + 1)}
          </strong>,
        );
        index = end + 2;
        continue;
      }
    }
    if (rest.startsWith('~~')) {
      const end = text.indexOf('~~', index + 2);
      if (end > index + 2) {
        push(<del key={`del-${index}`}>{renderInline(text.slice(index + 2, end), depth + 1)}</del>);
        index = end + 2;
        continue;
      }
    }
    if (text[index] === '[') {
      const link = /^\[([^\]]+)\]\(([^)\s]+)\)/.exec(rest);
      if (link !== null) {
        const href = safeHref(link[2] ?? '');
        const label = renderInline(link[1] ?? '', depth + 1);
        push(
          href === null ? (
            <span key={`link-text-${index}`}>{label}</span>
          ) : (
            <a key={`link-${index}`} href={href} target="_blank" rel="noreferrer noopener">
              {label}
            </a>
          ),
        );
        index += link[0].length;
        continue;
      }
    }
    if (text[index] === '*' || text[index] === '_') {
      const marker = text[index];
      if (marker === undefined) {
        break;
      }
      const end = text.indexOf(marker, index + 1);
      if (end > index + 1 && !/\s/.test(text[index + 1] ?? '') && !/\s/.test(text[end - 1] ?? '')) {
        push(<em key={`em-${index}`}>{renderInline(text.slice(index + 1, end), depth + 1)}</em>);
        index = end + 1;
        continue;
      }
    }
    if (text[index] === '\n') {
      push(<br key={`br-${index}`} />);
      index += 1;
      continue;
    }
    buffer += text[index];
    index += 1;
  }
  flush();
  return nodes;
}

function splitRow(line: string): string[] {
  let value = line.trim();
  if (value.startsWith('|')) {
    value = value.slice(1);
  }
  if (value.endsWith('|')) {
    value = value.slice(0, -1);
  }
  return value.split('|').map((cell) => cell.trim());
}

function tableSeparator(line: string): boolean {
  return /^\s*\|?\s*:?-{3,}:?\s*(\|\s*:?-{3,}:?\s*)+\|?\s*$/.test(line);
}

function startsBlock(lines: string[], index: number): boolean {
  const line = lines[index] ?? '';
  return (
    /^\s*$/.test(line) ||
    /^\s*```/.test(line) ||
    /^#{1,6}\s+/.test(line) ||
    /^\s*>\s?/.test(line) ||
    /^\s*[-*+]\s+/.test(line) ||
    /^\s*\d+[.)]\s+/.test(line) ||
    /^\s*(---|\*\*\*|___)\s*$/.test(line) ||
    (line.includes('|') && index + 1 < lines.length && tableSeparator(lines[index + 1] ?? ''))
  );
}

function parseBlocks(content: string): Block[] {
  const lines = content.replace(/\r\n?/g, '\n').split('\n');
  const blocks: Block[] = [];
  let index = 0;

  while (index < lines.length) {
    const line = lines[index] ?? '';
    if (/^\s*$/.test(line)) {
      index += 1;
      continue;
    }

    const fence = /^\s*```\s*([A-Za-z0-9_+-]*)\s*$/.exec(line);
    if (fence !== null) {
      const code: string[] = [];
      index += 1;
      while (index < lines.length && !/^\s*```\s*$/.test(lines[index] ?? '')) {
        code.push(lines[index] ?? '');
        index += 1;
      }
      if (index < lines.length) {
        index += 1;
      }
      blocks.push({ type: 'code', lang: fence[1] ?? '', text: code.join('\n') });
      continue;
    }

    const heading = /^(#{1,6})\s+(.*)$/.exec(line);
    if (heading !== null) {
      const level = Math.min(6, heading[1]?.length ?? 1) as 1 | 2 | 3 | 4 | 5 | 6;
      blocks.push({ type: 'heading', level, text: heading[2] ?? '' });
      index += 1;
      continue;
    }

    if (/^\s*(---|\*\*\*|___)\s*$/.test(line)) {
      blocks.push({ type: 'rule' });
      index += 1;
      continue;
    }

    if (/^\s*>\s?/.test(line)) {
      const quote: string[] = [];
      while (index < lines.length && /^\s*>\s?/.test(lines[index] ?? '')) {
        quote.push((lines[index] ?? '').replace(/^\s*>\s?/, ''));
        index += 1;
      }
      blocks.push({ type: 'quote', text: quote.join('\n') });
      continue;
    }

    if (/^\s*[-*+]\s+/.test(line)) {
      const items: string[] = [];
      while (index < lines.length && /^\s*[-*+]\s+/.test(lines[index] ?? '')) {
        items.push((lines[index] ?? '').replace(/^\s*[-*+]\s+/, ''));
        index += 1;
      }
      blocks.push({ type: 'list', ordered: false, items });
      continue;
    }

    if (/^\s*\d+[.)]\s+/.test(line)) {
      const items: string[] = [];
      while (index < lines.length && /^\s*\d+[.)]\s+/.test(lines[index] ?? '')) {
        items.push((lines[index] ?? '').replace(/^\s*\d+[.)]\s+/, ''));
        index += 1;
      }
      blocks.push({ type: 'list', ordered: true, items });
      continue;
    }

    if (line.includes('|') && index + 1 < lines.length && tableSeparator(lines[index + 1] ?? '')) {
      const headers = splitRow(line);
      const rows: string[][] = [];
      index += 2;
      while (index < lines.length && (lines[index] ?? '').includes('|')) {
        rows.push(splitRow(lines[index] ?? ''));
        index += 1;
      }
      blocks.push({ type: 'table', headers, rows });
      continue;
    }

    const paragraph: string[] = [line];
    index += 1;
    while (index < lines.length && !startsBlock(lines, index)) {
      paragraph.push(lines[index] ?? '');
      index += 1;
    }
    blocks.push({ type: 'paragraph', text: paragraph.join('\n') });
  }

  return blocks;
}

export function MarkdownContent(props: { content: string }) {
  const blocks = useMemo(() => parseBlocks(props.content), [props.content]);
  return (
    <div className="lp-ai-markdown">
      {blocks.map((block, index) => {
        const key = `${block.type}-${index}`;
        if (block.type === 'code') {
          return (
            <pre key={key} className="lp-ai-code">
              <code className={block.lang === '' ? undefined : `language-${block.lang}`}>
                {block.text}
              </code>
            </pre>
          );
        }
        if (block.type === 'heading') {
          const Heading = HEADINGS[block.level];
          return (
            <Heading key={key} className="lp-ai-markdown-heading">
              {renderInline(block.text)}
            </Heading>
          );
        }
        if (block.type === 'quote') {
          return (
            <blockquote key={key} className="lp-ai-markdown-quote">
              {renderInline(block.text)}
            </blockquote>
          );
        }
        if (block.type === 'list') {
          const List = block.ordered ? 'ol' : 'ul';
          return (
            <List key={key} className="lp-ai-markdown-list">
              {block.items.map((item, itemIndex) => (
                // biome-ignore lint/suspicious/noArrayIndexKey: model output is immutable per render and position is the only identity while the answer streams in.
                <li key={`${key}-${itemIndex}`}>{renderInline(item)}</li>
              ))}
            </List>
          );
        }
        if (block.type === 'table') {
          return (
            <table key={key} className="lp-ai-markdown-table">
              <thead>
                <tr>
                  {block.headers.map((header, headerIndex) => (
                    // biome-ignore lint/suspicious/noArrayIndexKey: table columns have no identity of their own.
                    <th key={`${key}-h-${headerIndex}`}>{renderInline(header)}</th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {block.rows.map((row, rowIndex) => (
                  // biome-ignore lint/suspicious/noArrayIndexKey: rows are positional Markdown records.
                  <tr key={`${key}-r-${rowIndex}`}>
                    {row.map((cell, cellIndex) => (
                      // biome-ignore lint/suspicious/noArrayIndexKey: cells are positional Markdown records.
                      <td key={`${key}-r-${rowIndex}-c-${cellIndex}`}>{renderInline(cell)}</td>
                    ))}
                  </tr>
                ))}
              </tbody>
            </table>
          );
        }
        if (block.type === 'rule') {
          return <hr key={key} className="lp-ai-markdown-rule" />;
        }
        return (
          <p key={key} className="lp-ai-markdown-paragraph">
            {renderInline(block.text)}
          </p>
        );
      })}
    </div>
  );
}
