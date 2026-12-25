// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import assert from 'node:assert/strict';
import { beforeEach, describe, it } from 'node:test';
import { offenders, scan } from './check-ux-antipatterns.mjs';

const TSX = 'src/screens/demo/Demo.tsx';
const I18N = 'src/i18n/common/messages-zh.ts';

const rulesFor = (source, file) => {
  offenders.length = 0;
  scan(source, file);
  return offenders.map((entry) => `${entry.rule}:${entry.field}`);
};

beforeEach(() => {
  offenders.length = 0;
});

describe('the UX anti-pattern gate', () => {
  it('flags an i18n sentence that asks for an account id', () => {
    const source = ["export const zh = {", "  'org.members.needUserId': '要填一个账号 id',", "};"].join(
      '\n',
    );
    assert.deepEqual(rulesFor(source, I18N), ['UX001:org.members.needUserId']);
  });

  it('honours an inline ux-allow marker', () => {
    const source = [
      'export const zh = {',
      '  // ux-allow UX001: the fixture is deliberately explaining the marker',
      "  'org.members.needUserId': '要填一个账号 id',",
      '};',
    ].join('\n');
    assert.deepEqual(rulesFor(source, I18N), []);
  });

  it('flags a comma-separated multi-value field', () => {
    const source = 'const ids = values.ownerUserIds.split(",");';
    assert.deepEqual(rulesFor(source, TSX), ['UX002:ownerUserIds']);
  });

  it('flags an id-shaped Form.Item that uses a text input', () => {
    const source = '<Form.Item name="scriptId"><Input /></Form.Item>';
    assert.deepEqual(rulesFor(source, TSX), ['UX003:scriptId']);
  });

  it('accepts an id-shaped Form.Item that uses a selector', () => {
    const source = '<Form.Item name="scriptId"><Select options={[]} /></Form.Item>';
    assert.deepEqual(rulesFor(source, TSX), []);
  });

  it('flags a raw id column without a readable render', () => {
    const source = [
      "import type { TableProps } from 'antd';",
      'const columns: TableProps<Row>["columns"] = [',
      "  { title: 'Created by', dataIndex: 'createdBy' },",
      '];',
    ].join('\n');
    assert.deepEqual(rulesFor(source, TSX), ['UX004:createdBy']);
  });

  it('accepts a raw id column rendered through ActorName', () => {
    const source = [
      "import type { TableProps } from 'antd';",
      'const columns: TableProps<Row>["columns"] = [',
      "  { title: 'Created by', dataIndex: 'createdBy', render: (value) => <ActorName actor={value} /> },",
      '];',
    ].join('\n');
    assert.deepEqual(rulesFor(source, TSX), []);
  });

  it('flags a raw enum column and accepts a mapped one', () => {
    const raw = [
      "import type { TableProps } from 'antd';",
      'const columns: TableProps<Row>["columns"] = [',
      "  { title: 'Action', dataIndex: 'action' },",
      '];',
    ].join('\n');
    assert.deepEqual(rulesFor(raw, TSX), ['UX005:action']);

    const mapped = raw.replace(
      "dataIndex: 'action' }",
      "dataIndex: 'action', render: (value) => actionLabel(value) }",
    );
    assert.deepEqual(rulesFor(mapped, TSX), []);
  });

  it('flags an id printed as a detail value and skips a conditional', () => {
    assert.deepEqual(rulesFor('const item = { children: props.run.id };', TSX), [
      'UX006:props.run.id',
    ]);
    assert.deepEqual(
      rulesFor(
        'const item = { children: selected.subRunId && selected.subRunDefinitionId ? "x" : "y" };',
        TSX,
      ),
      [],
    );
  });

  it('flags a free-text secret ref area', () => {
    const source = '<Form.Item name="secretRefs"><Input.TextArea /></Form.Item>';
    assert.deepEqual(rulesFor(source, TSX), ['UX007:secretRefs']);
  });

  it('keeps the public MCP client id out of the gate', () => {
    const source = '<Form.Item name="clientId"><Input /></Form.Item>';
    assert.deepEqual(rulesFor(source, 'src/screens/system/McpClientsCard.tsx'), []);
  });
});
