// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AssetFilesScreen } from './AssetFiles';
import type { Reporter } from '../components/FailureAlert';
import { FailureReporterProvider } from '../components/FailureReporter';
import { PermissionProvider } from '../permissions/PermissionProvider';
import { GrantAll } from '../test/permissions';

/**
 * The read-only file view keeps two pairs apart: an empty directory and one that could not be read, and a
 * file the editor may show and one it may not. The first is the screen's own sentence; the second decides
 * whether a button exists at all.
 */

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

type Handler = (url: string, init?: RequestInit) => Promise<Response>;
let handler: Handler;
let fetchMock: ReturnType<typeof vi.fn>;

beforeEach(() => {
  handler = async () => answered(404, {});
  fetchMock = vi.fn((url: string | URL | Request, init?: RequestInit) =>
    handler(String(url), init),
  );
  vi.stubGlobal('fetch', fetchMock);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function reporter() {
  const slots = new Map<string, ReturnType<typeof vi.fn<(answer: unknown) => void>>>();
  const report: Reporter = (owner: string) => {
    let write = slots.get(owner);
    if (write === undefined) {
      write = vi.fn();
      slots.set(owner, write);
    }
    return write;
  };
  return { report, slots };
}

const ASSET = {
  id: 'a-1',
  name: 'edge-1',
  host: '10.0.0.1',
  port: 22,
  username: 'ops',
  authType: 'PASSWORD' as const,
  hostKeyFingerprint: 'SHA-256:abc',
  remark: null,
  createdAtEpochMillis: Date.parse('2026-11-09T12:00:00Z'),
  updatedAtEpochMillis: Date.parse('2026-11-09T12:00:00Z'),
};

const ROOT = {
  path: '/',
  parent: null,
  entries: [
    {
      name: 'etc',
      type: 'DIR',
      size: 4096,
      mtimeEpochMillis: Date.parse('2026-11-09T12:00:00Z'),
      mode: '0755',
      owner: 'root',
      group: 'root',
      link: null,
      editable: false,
    },
    {
      name: 'hello.txt',
      type: 'FILE',
      size: 6,
      mtimeEpochMillis: Date.parse('2026-11-09T12:00:00Z'),
      mode: '0644',
      owner: 'ops',
      group: 'ops',
      link: null,
      editable: true,
    },
    {
      name: 'big.bin',
      type: 'FILE',
      size: 2097152,
      mtimeEpochMillis: Date.parse('2026-11-09T12:00:00Z'),
      mode: '0600',
      owner: 'ops',
      group: 'ops',
      link: null,
      editable: false,
    },
  ],
};

describe('the read-only file view', () => {
  it('enters a directory and shows a text file in the drawer', async () => {
    handler = async (url) => {
      if (url === '/api/v1/assets/a-1/files?path=%2F') {
        return answered(200, ROOT);
      }
      if (url === '/api/v1/assets/a-1/files?path=%2Fetc') {
        return answered(200, {
          path: '/etc',
          parent: '/',
          entries: [
            {
              ...ROOT.entries[1],
              name: 'hosts',
              size: 12,
            },
          ],
        });
      }
      if (url === '/api/v1/assets/a-1/files/text?path=%2Fhello.txt') {
        return answered(200, {
          path: '/hello.txt',
          content: 'hello\n',
          sha256: 'a'.repeat(64),
          size: 6,
          mode: '0644',
          mtimeEpochMillis: Date.parse('2026-11-09T12:00:00Z'),
          owner: 'ops',
          group: 'ops',
        });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <AssetFilesScreen asset={ASSET} onBack={() => undefined} />
        </FailureReporterProvider>
      </GrantAll>,
    );

    await screen.findByText('hello.txt');
    // A file past the text ceiling keeps a disabled view button, because the edit would always be refused.
    const views = () => screen.getAllByRole('button', { name: /查\s*看/ }) as HTMLButtonElement[];
    expect(views().filter((button) => button.disabled)).toHaveLength(1);

    await userEvent.setup().click(screen.getByRole('button', { name: 'etc/' }));
    await screen.findByText('hosts');

    await userEvent.setup().click(screen.getByRole('button', { name: '/' }));
    await screen.findByText('hello.txt');
    const view = views().find((button) => !button.disabled);
    expect(view).toBeTruthy();
    await userEvent.setup().click(view as HTMLButtonElement);
    await screen.findByText('/hello.txt');
    expect((screen.getByRole('textbox') as HTMLTextAreaElement).value).toBe('hello\n');
  });

  it('saves the draft under the digest it read', async () => {
    const sha = 'a'.repeat(64);
    handler = async (url, init) => {
      if (url === '/api/v1/assets/a-1/files?path=%2F') {
        return answered(200, {
          path: '/',
          parent: null,
          entries: [ROOT.entries[1]],
        });
      }
      if (url === '/api/v1/assets/a-1/files/text?path=%2Fhello.txt') {
        return answered(200, {
          path: '/hello.txt',
          content: 'hello\n',
          sha256: sha,
          size: 6,
          mode: '0644',
          mtimeEpochMillis: Date.parse('2026-11-09T12:00:00Z'),
          owner: 'ops',
          group: 'ops',
        });
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/assets/a-1/files/text' && init?.method === 'PUT') {
        return answered(200, { path: '/hello.txt', size: 7, sha256: 'b'.repeat(64) });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <AssetFilesScreen asset={ASSET} onBack={() => undefined} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    await screen.findByText('hello.txt');
    await userEvent.setup().click(screen.getByRole('button', { name: /查\s*看/ }));

    await screen.findByText('/hello.txt');
    const area = screen.getByRole('textbox');
    expect((area as HTMLTextAreaElement).value).toBe('hello\n');
    await userEvent.setup().clear(area);
    await userEvent.setup().type(area, 'edited\n');
    await userEvent.setup().click(screen.getByRole('button', { name: /保\s*存/ }));

    await screen.findByText('已保存 /hello.txt');
    const put = fetchMock.mock.calls.find(
      ([url, init]) =>
        String(url) === '/api/v1/assets/a-1/files/text' &&
        (init as RequestInit | undefined)?.method === 'PUT',
    );
    if (put === undefined) {
      throw new Error('the save did not send a PUT');
    }
    expect(JSON.parse(String((put[1] as RequestInit).body))).toEqual({
      path: '/hello.txt',
      content: 'edited\n',
      expectedSha256: sha,
    });
  });

  it('keeps the draft and says the file changed when the save conflicts', async () => {
    handler = async (url, init) => {
      if (url === '/api/v1/assets/a-1/files?path=%2F') {
        return answered(200, { path: '/', parent: null, entries: [ROOT.entries[1]] });
      }
      if (url === '/api/v1/assets/a-1/files/text?path=%2Fhello.txt') {
        return answered(200, {
          path: '/hello.txt',
          content: 'hello\n',
          sha256: 'a'.repeat(64),
          size: 6,
          mode: '0644',
          mtimeEpochMillis: Date.parse('2026-11-09T12:00:00Z'),
          owner: 'ops',
          group: 'ops',
        });
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/assets/a-1/files/text' && init?.method === 'PUT') {
        return answered(409, { error: 'changed since it was read', code: 'CONFLICT' });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <AssetFilesScreen asset={ASSET} onBack={() => undefined} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    await screen.findByText('hello.txt');
    await userEvent.setup().click(screen.getByRole('button', { name: /查\s*看/ }));
    await screen.findByText('/hello.txt');
    const area = screen.getByRole('textbox');
    await userEvent.setup().clear(area);
    await userEvent.setup().type(area, 'mine\n');
    await userEvent.setup().click(screen.getByRole('button', { name: /保\s*存/ }));

    await screen.findByText('文件已被别人改过；本地文本还在，重新读取后合并。');
    expect((screen.getByRole('textbox') as HTMLTextAreaElement).value).toBe('mine\n');
  });

  it('shows the owner and group and sends the mode the operator typed', async () => {
    handler = async (url, init) => {
      if (url === '/api/v1/assets/a-1/files?path=%2F') {
        return answered(200, { path: '/', parent: null, entries: [ROOT.entries[1]] });
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/assets/a-1/files/chmod' && init?.method === 'POST') {
        return answered(200, {});
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <AssetFilesScreen asset={ASSET} onBack={() => undefined} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    await screen.findByText('hello.txt');
    expect(screen.getByText('ops / ops')).toBeTruthy();

    const row = screen.getByText('hello.txt').closest('tr');
    if (row === null) {
      throw new Error('the file row is not in a table row');
    }
    await userEvent.setup().click(within(row).getByRole('button', { name: /权\s*限/ }));

    const input = (await screen.findByRole('textbox')) as HTMLInputElement;
    expect(input.value).toBe('644');
    await userEvent.setup().clear(input);
    await userEvent.setup().type(input, '600');
    expect(screen.getByText('效果：rw-------（000–777，不含 setuid/setgid/sticky）')).toBeTruthy();

    await userEvent.setup().click(screen.getByRole('button', { name: /保\s*存/ }));
    await screen.findByText('已把 hello.txt 的权限改为 0600');

    const sent = fetchMock.mock.calls.find(
      ([url, init]) =>
        String(url) === '/api/v1/assets/a-1/files/chmod' &&
        (init as RequestInit | undefined)?.method === 'POST',
    );
    if (sent === undefined) {
      throw new Error('the dialog did not send a chmod');
    }
    expect(JSON.parse(String((sent[1] as RequestInit).body))).toEqual({
      path: '/hello.txt',
      mode: '0600',
    });
  });

  it('extracts an archive row into the directory the operator names', async () => {
    const archive = {
      ...ROOT.entries[1],
      name: 'bundle.zip',
      size: 12,
      editable: false,
    };
    handler = async (url, init) => {
      if (url === '/api/v1/assets/a-1/files?path=%2F') {
        return answered(200, { path: '/', parent: null, entries: [archive] });
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/assets/a-1/files/extract' && init?.method === 'POST') {
        return answered(200, { files: 2, bytes: 6 });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <AssetFilesScreen asset={ASSET} onBack={() => undefined} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    await screen.findByText('bundle.zip');

    const row = screen.getByText('bundle.zip').closest('tr');
    if (row === null) {
      throw new Error('the archive row is not in a table row');
    }
    await userEvent.setup().click(within(row).getByRole('button', { name: /解\s*压/ }));

    const dialog = await screen.findByRole('dialog');
    await userEvent.setup().click(within(dialog).getByRole('button', { name: /解\s*压/ }));

    await screen.findByText('已解压 2 个文件（6 字节）');
    const sent = fetchMock.mock.calls.find(
      ([url, init]) =>
        String(url) === '/api/v1/assets/a-1/files/extract' &&
        (init as RequestInit | undefined)?.method === 'POST',
    );
    if (sent === undefined) {
      throw new Error('the dialog did not send an extract');
    }
    expect(JSON.parse(String((sent[1] as RequestInit).body))).toEqual({
      path: '/bundle.zip',
      targetPath: '/',
      replace: false,
    });
  });

  it('compresses the selected rows into the zip path the operator names', async () => {
    const first = { ...ROOT.entries[1], name: 'a.txt' };
    const second = { ...ROOT.entries[1], name: 'b.txt' };
    handler = async (url, init) => {
      if (url === '/api/v1/assets/a-1/files?path=%2F') {
        return answered(200, { path: '/', parent: null, entries: [first, second] });
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/assets/a-1/files/compress' && init?.method === 'POST') {
        return answered(200, { path: '/archive.zip', size: 123, sha256: 'c'.repeat(64) });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <AssetFilesScreen asset={ASSET} onBack={() => undefined} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    await screen.findByText('a.txt');

    const rowOf = (name: string) => {
      const row = screen.getByText(name).closest('tr');
      if (row === null) {
        throw new Error(`the ${name} row is not in a table row`);
      }
      return row;
    };
    await userEvent.setup().click(within(rowOf('a.txt')).getByRole('checkbox'));
    await userEvent.setup().click(within(rowOf('b.txt')).getByRole('checkbox'));
    await userEvent.setup().click(screen.getByRole('button', { name: '压缩选中项' }));

    const dialog = await screen.findByRole('dialog');
    await userEvent.setup().click(within(dialog).getByRole('button', { name: '压缩选中项' }));

    await screen.findByText('已创建 /archive.zip（123 字节）');
    const sent = fetchMock.mock.calls.find(
      ([url, init]) =>
        String(url) === '/api/v1/assets/a-1/files/compress' &&
        (init as RequestInit | undefined)?.method === 'POST',
    );
    if (sent === undefined) {
      throw new Error('the dialog did not send a compress');
    }
    expect(JSON.parse(String((sent[1] as RequestInit).body))).toEqual({
      paths: ['/a.txt', '/b.txt'],
      targetPath: '/archive.zip',
      replace: false,
    });
  });

  it('does not claim a refused directory is empty', async () => {
    let reads = 0;
    handler = async (url) => {
      if (url === '/api/v1/assets/a-1/files?path=%2F') {
        reads += 1;
        return answered(403, { error: 'principal may not READ_FILES', code: 'FORBIDDEN' });
      }
      return answered(404, {});
    };
    const { report, slots } = reporter();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <AssetFilesScreen asset={ASSET} onBack={() => undefined} />
        </FailureReporterProvider>
      </GrantAll>,
    );

    await screen.findByText('没读到目录');
    expect(screen.queryByText('这个目录是空的')).toBeNull();
    // The directory panel owns the refusal and its retry; only a shell decision would travel further.
    expect(screen.getByText('权限不足')).toBeTruthy();
    expect(slots.get('asset-files')?.mock.calls.at(-1)?.[0]).toBeNull();

    const before = reads;
    await userEvent.setup().click(screen.getByRole('button', { name: /重\s*试/ }));
    await waitFor(() => expect(reads).toBeGreaterThan(before));
  });

  // Two 11-row directories exercise the same page-reset behaviour without exceeding the default budget on slower CI workers.
  it('opens a directory on its first page even when the previous one was left on its last', {
    timeout: 30_000,
  }, async () => {
    const files = (prefix: string, count: number) =>
      Array.from({ length: count }, (_, index) => ({
        name: `${prefix}${String(index).padStart(3, '0')}.txt`,
        type: 'FILE' as const,
        size: 6,
        mtimeEpochMillis: Date.parse('2026-11-09T12:00:00Z'),
        mode: '0644',
        owner: 'ops',
        group: 'ops',
        link: null,
        editable: true,
      }));
    const big = {
      name: 'big',
      type: 'DIR' as const,
      size: 4096,
      mtimeEpochMillis: Date.parse('2026-11-09T12:00:00Z'),
      mode: '0755',
      owner: 'ops',
      group: 'ops',
      link: null,
      editable: false,
    };
    handler = async (url) => {
      if (url === '/api/v1/assets/a-1/files?path=%2F') {
        return answered(200, { path: '/', parent: null, entries: [big] });
      }
      if (url === '/api/v1/assets/a-1/files?path=%2Fbig') {
        return answered(200, {
          path: '/big',
          parent: '/',
          entries: [...files('f', 10), { ...big, name: 'deeper' }],
        });
      }
      if (url === '/api/v1/assets/a-1/files?path=%2Fbig%2Fdeeper') {
        return answered(200, { path: '/big/deeper', parent: '/big', entries: files('g', 11) });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <AssetFilesScreen asset={ASSET} onBack={() => undefined} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    await userEvent.setup().click(await screen.findByRole('button', { name: 'big/' }));
    await screen.findByText('f000.txt');

    const secondPage = document.querySelector('.ant-pagination-item-2 a');
    if (secondPage === null) {
      throw new Error('the directory did not paginate');
    }
    await userEvent.setup().click(secondPage);
    await screen.findByText('deeper/');
    await userEvent.setup().click(screen.getByRole('button', { name: 'deeper/' }));

    // The larger previous directory must not hand its page down: two pages here, and the first is shown.
    await screen.findByText('g000.txt');
    expect(screen.queryByText('g010.txt')).toBeNull();
    expect(document.querySelector('.ant-pagination-item-active')?.textContent).toBe('1');
  });

  it('keeps the browser and hides every write control for a READ_FILES-only role', async () => {
    handler = async (url) => {
      if (url === '/api/v1/assets/a-1/files?path=%2F') {
        return answered(200, { path: '/', parent: null, entries: [ROOT.entries[1]] });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <PermissionProvider
        tenant="t-1"
        loader={async () => ({
          userId: 'reader',
          tenantId: 't-1',
          platformAdmin: false,
          roles: [],
          actions: ['READ_FILES'],
          menus: [],
          buttons: ['assets.files'],
          scopes: {},
        })}
      >
        <FailureReporterProvider report={report}>
          <AssetFilesScreen asset={ASSET} onBack={() => undefined} />
        </FailureReporterProvider>
      </PermissionProvider>,
    );

    await screen.findByText('hello.txt');
    // The read half stays: the row still offers its preview and download.
    expect(screen.getByRole('button', { name: /查\s*看/ })).toBeTruthy();
    expect(screen.getByRole('button', { name: /下\s*载/ })).toBeTruthy();
    // Every write control is a MANAGE_FILES decision and must not be offered.
    expect(screen.queryByRole('button', { name: /上\s*传/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /新建目录/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /重命名/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /权\s*限/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /删\s*除/ })).toBeNull();
  });
});
