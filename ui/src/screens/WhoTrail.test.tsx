// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import type { ReactNode } from 'react';
import {
  ACCOUNT_CREATE_ACTION,
  BOOTSTRAP_ACTION,
  PASSWORD_RESET_ACTION,
  type Failure,
  type OwnTrail,
} from '../api/api';
import { App } from '../App';
import { OwnTrailList } from './me/OwnTrailList';
import { WhoMovedIt } from './me/WhoMovedIt';
import { useUiLocale } from '../i18n/i18n';

afterEach(cleanup);

/**
 * Both surfaces of one read: the rotate card's answer lines and the signed-in screen's list. The behaviors
 * pinned here were one-shot CDP scripts before the frontend gained a test harness - now a mutation red on
 * the same claims without building a jar or starting a Chrome.
 */
function Harness(props: { view: ReactNode }) {
  useUiLocale();
  return <div>{props.view}</div>;
}

const INSTANT = Date.parse('2026-11-08T06:00:00Z');

function event(overrides: Partial<OwnTrail['events'][number]> = {}): OwnTrail['events'][number] {
  return {
    seq: 1,
    occurredAtEpochMillis: INSTANT,
    action: PASSWORD_RESET_ACTION,
    detail: 'detail',
    actor: 'actor-id',
    actorDisplayName: null,
    ...overrides,
  };
}

function trail(
  events: OwnTrail['events'],
  complete = true,
  eventsRead = events.length + 5,
): OwnTrail {
  return { events, complete, eventsRead };
}

const NO_ANSWER: Failure = {
  kind: 'unreachable',
  code: null,
  message: { key: 'failure.unreachable' },
  detail: { text: 'connection refused' },
};

describe('the rotate card while the trail read is in flight', () => {
  it('renders nothing rather than a sentence that flashes and is replaced', () => {
    const { container } = render(<Harness view={<WhoMovedIt reading={null} />} />);
    expect(container.textContent).toBe('');
  });
});

describe('the first-password answer on the rotate card', () => {
  it('names the account that handed over the first password', () => {
    render(
      <Harness
        view={
          <WhoMovedIt
            reading={trail([
              event({
                action: ACCOUNT_CREATE_ACTION,
                actor: 'creator-id',
                actorDisplayName: 'Ann Admin',
              }),
            ])}
          />
        }
      />,
    );
    expect(screen.getByText(/把这个账号的第一道口令交给你/).textContent).toContain('Ann Admin');
  });

  it('answers the bootstrap row about the deployment, not about a person', () => {
    render(
      <Harness
        view={
          <WhoMovedIt reading={trail([event({ action: BOOTSTRAP_ACTION, actor: 'system' })])} />
        }
      />,
    );
    expect(screen.getByText(/部署引导出来的，第一道口令来自部署时的配置/)).toBeTruthy();
    expect(screen.queryByText(/system/)).toBeNull();
  });

  it('falls back to the actor id when the roster has no name for the creator', () => {
    render(
      <Harness
        view={
          <WhoMovedIt
            reading={trail([
              event({ action: ACCOUNT_CREATE_ACTION, actor: 'creator-id', actorDisplayName: null }),
            ])}
          />
        }
      />,
    );
    expect(screen.getByText(/是账号 creator-id 在 .* 把这个账号的第一道口令交给你/)).toBeTruthy();
  });

  it('answers the reset first and the handover second when both rows are in the read', () => {
    render(
      <Harness
        view={
          <WhoMovedIt
            reading={trail([
              event({
                action: PASSWORD_RESET_ACTION,
                actor: 'mover-id',
                actorDisplayName: 'Bob Admin',
                seq: 2,
              }),
              event({
                action: ACCOUNT_CREATE_ACTION,
                actor: 'creator-id',
                actorDisplayName: 'Ann Admin',
                seq: 1,
              }),
            ])}
          />
        }
      />,
    );
    // antd 6 renders a Paragraph as a div.ant-typography, not a p, so the
    // order is read off the whole text rather than off a tag name.
    const text = document.body.textContent ?? '';
    const resetAt = text.indexOf('重置了你的口令');
    const handoutAt = text.indexOf('第一道口令');
    expect(resetAt).toBeGreaterThanOrEqual(0);
    expect(handoutAt).toBeGreaterThan(resetAt);
    expect(text).toContain('Bob Admin');
    expect(text).toContain('Ann Admin');
  });

  it('keeps the unavailable sentence for a read that could not be answered', () => {
    render(<Harness view={<WhoMovedIt reading={NO_ANSWER} />} />);
    expect(screen.getByText('这一问现在没有答案——这不等于没人动过你的口令。')).toBeTruthy();
  });

  it('says which part the walk did not read when it stopped before the beginning', () => {
    render(<Harness view={<WhoMovedIt reading={trail([event()], false, 20)} />} />);
    expect(
      screen.getByText(/这一次只从链的末尾往回读到 20 条，更早的改动可能还在没读到的那一段里/),
    ).toBeTruthy();
  });
});

describe("the signed-in screen list of the account's own trail", () => {
  it('renders nothing while the read is in flight', () => {
    const { container } = render(<Harness view={<OwnTrailList reading={null} />} />);
    expect(container.textContent).toBe('');
  });

  it('lists what the chain records, named where the roster still knows the actor', () => {
    render(
      <Harness
        view={
          <OwnTrailList
            reading={trail([
              event({ actor: 'gone-id', actorDisplayName: null, seq: 2 }),
              event({
                action: ACCOUNT_CREATE_ACTION,
                actor: 'creator-id',
                actorDisplayName: 'Ann Admin',
                seq: 1,
              }),
            ])}
          />
        }
      />,
    );
    // The scrollable table renders a hidden measure row inside the body; count the data rows only.
    const rows = Array.from(document.querySelectorAll('tbody tr.ant-table-row')).map(
      (row) => row.textContent,
    );
    expect(rows).toHaveLength(2);
    // The action column reads as the operator's language where a segment is known (`identity` -> 身份,
    // `create` -> 创建) and keeps the unknown segments verbatim rather than dropping them.
    expect(rows[0]).toContain('身份 · password · reset');
    expect(rows[0]).toContain('gone-id');
    expect(rows[1]).toContain('身份 · user · 创建');
    expect(rows[1]).toContain('Ann Admin');
  });

  it('says what the walk reached when it stopped before the beginning', () => {
    render(<Harness view={<OwnTrailList reading={trail([event()], false, 20)} />} />);
    expect(
      screen.getByText(/这一次只从链的末尾往回读到 20 条，所以更旧的事可能还在没读到的那一段里/),
    ).toBeTruthy();
  });

  it('lists every row the read returns - the bound lives in the read now', () => {
    const many = Array.from({ length: 50 }, (_, index) => event({ seq: 50 - index }));
    render(<Harness view={<OwnTrailList reading={trail(many)} />} />);
    expect(document.querySelectorAll('tbody tr.ant-table-row')).toHaveLength(50);
    expect(screen.queryByText(/没有列在这一屏/)).toBeNull();
    expect(screen.queryByText(/往回读到/)).toBeNull();
  });

  it("keeps its own unavailable sentence, which is not the rotate card's", () => {
    render(<Harness view={<OwnTrailList reading={NO_ANSWER} />} />);
    expect(screen.getByText('这份记录现在读不到。')).toBeTruthy();
  });
});

describe('the signed-out screen', () => {
  it('paints no stray comma beside the card (a stray comma seen in a browser pass, fixed there)', async () => {
    const original = globalThis.fetch;
    // a 401 session probe is the normal first paint: the console lands on the sign-in card
    globalThis.fetch = (async () =>
      new Response(JSON.stringify({ error: 'not signed in' }), { status: 401 })) as typeof fetch;
    try {
      const { container } = render(<App />);
      // the probe's 401 lands the console on the sign-in card; wait for it rather than for one microtask
      await waitFor(() => expect(screen.getByText('登录')).toBeTruthy());
      // the comma renders as a bare text node, not an element - walking text nodes is the only way to see it
      const walker = document.createTreeWalker(container, NodeFilter.SHOW_TEXT);
      const strays: string[] = [];
      while (walker.nextNode()) {
        if ((walker.currentNode.textContent ?? '').trim() === ',') {
          strays.push('comma');
        }
      }
      expect(strays).toEqual([]);
    } finally {
      globalThis.fetch = original;
    }
  });
});
