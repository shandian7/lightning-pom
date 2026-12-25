// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useMemo } from 'react';
import { HEADINGS, parseBlocks, renderInline } from './markdownParser';

/**
 * A small, safe Markdown renderer for model output.
 *
 * <p>Model output is untrusted. This component therefore never builds HTML strings and never uses
 * {@code dangerouslySetInnerHTML}: every block and inline span becomes a React element, so text that
 * looks like markup is rendered as text. Links are limited to http(s) and mailto; anything else stays
 * plain text.
 */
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
