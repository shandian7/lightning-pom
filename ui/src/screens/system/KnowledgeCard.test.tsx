// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { App as AntApp } from 'antd';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type {
  Failure,
  KbChunkView,
  KbDatasetView,
  KbDocumentView,
  KbSearchView,
  PermissionView,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { PermissionProvider } from '../../permissions/PermissionProvider';
import { KnowledgeCard } from './KnowledgeCard';
import { DEFAULT_DATASET_ID, MAX_FILE_BYTES } from './knowledge/model';

const DATASET: KbDatasetView = {
  id: 'ds-1',
  name: 'Operations',
  description: 'Runbooks',
  topK: 5,
  scoreThreshold: 0.3,
  status: 'ACTIVE',
  createdBy: 'owner',
  createdAt: '2026-12-08T00:00:00Z',
  updatedAt: '2026-12-08T00:00:00Z',
};

const SECOND_DATASET: KbDatasetView = {
  ...DATASET,
  id: 'ds-2',
  name: 'Security',
  description: null,
  topK: 8,
  scoreThreshold: 0.2,
};

const DEFAULT_DATASET: KbDatasetView = {
  ...DATASET,
  id: DEFAULT_DATASET_ID,
  name: 'Default',
  description: null,
};

const ARCHIVED_DATASET: KbDatasetView = {
  ...DATASET,
  id: 'ds-archived',
  name: 'Old runbooks',
  status: 'ARCHIVED',
};

const DOCUMENT: KbDocumentView = {
  id: 'doc-1',
  datasetId: DATASET.id,
  title: 'Runbook one',
  sourceType: 'SOP',
  sourceRef: 'runbook.md',
  chunkCount: 2,
  createdBy: 'owner',
  createdAt: '2026-12-08T00:00:00Z',
  updatedAt: '2026-12-08T00:00:00Z',
};

const CHUNKS: KbChunkView[] = [
  { id: 'chunk-1', ordinal: 0, heading: 'Intro', content: 'Rotate keys', tokenCount: 4 },
  { id: 'chunk-2', ordinal: 1, heading: 'Backup', content: 'Restore database', tokenCount: 5 },
];

type Call = { url: string; method: string; body: string | null };
type Answer = (url: string, method: string, body: string | null) => Response;

const calls: Call[] = [];
let datasets: KbDatasetView[];
let documents: KbDocumentView[];
let chunks: KbChunkView[];
let searchAnswer: (mode: string) => Response;
let answer: Answer;
let slots: Map<string, ReturnType<typeof vi.fn<(answer: Failure | null) => void>>>;
let report: Reporter;

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function refusal(status = 403, code = 'FORBIDDEN'): Response {
  return json({ error: 'refused by the test', code }, status);
}

function defaultAnswer(url: string, method: string, body: string | null): Response {
  if (url === '/api/v1/csrf') {
    return json({ token: 'csrf', headerName: 'X-CSRF' });
  }
  if (url === '/api/v1/kb/datasets' && method === 'GET') {
    return json(datasets);
  }
  if (url === '/api/v1/kb/datasets' && method === 'POST') {
    const values = JSON.parse(body ?? '{}') as {
      name: string;
      description?: string | null;
      topK?: number;
      scoreThreshold?: number;
    };
    const created: KbDatasetView = {
      ...DATASET,
      id: 'ds-new',
      name: values.name,
      description: values.description ?? null,
      topK: values.topK ?? 5,
      scoreThreshold: values.scoreThreshold ?? 0.3,
    };
    datasets = [...datasets, created];
    return json(created);
  }
  const datasetPath = /^\/api\/v1\/kb\/datasets\/([^/?]+)$/.exec(url);
  if (datasetPath !== null && method === 'PUT') {
    const id = datasetPath[1];
    const values = JSON.parse(body ?? '{}') as Partial<KbDatasetView>;
    let updated = DATASET;
    datasets = datasets.map((item) => {
      if (item.id !== id) {
        return item;
      }
      updated = { ...item, ...values };
      return updated;
    });
    return json(updated);
  }
  if (datasetPath !== null && method === 'DELETE') {
    const id = datasetPath[1];
    datasets = datasets.map((item) => (item.id === id ? { ...item, status: 'ARCHIVED' } : item));
    return new Response(null, { status: 204 });
  }
  if (url.startsWith('/api/v1/kb/documents?') && method === 'GET') {
    const query = new URL(url, 'https://console.test').searchParams;
    const current = Number(query.get('current') ?? '1');
    const size = Number(query.get('size') ?? '10');
    const datasetId = query.get('datasetId');
    const filtered = documents.filter((item) => item.datasetId === datasetId);
    const start = (current - 1) * size;
    const records = filtered.slice(start, start + size);
    return json({
      records,
      total: filtered.length,
      current,
      size,
      pages: Math.max(1, Math.ceil(filtered.length / size)),
    });
  }
  if (url === '/api/v1/kb/documents' && method === 'POST') {
    const values = JSON.parse(body ?? '{}') as {
      title: string;
      sourceType: string;
      sourceRef: string;
      content: string;
      datasetId: string;
    };
    const created: KbDocumentView = {
      ...DOCUMENT,
      id: 'doc-new',
      datasetId: values.datasetId,
      title: values.title,
      sourceType: values.sourceType,
      sourceRef: values.sourceRef,
      chunkCount: 1,
    };
    documents = [created, ...documents];
    return json(created);
  }
  const chunksPath = /^\/api\/v1\/kb\/documents\/([^/]+)\/chunks$/.exec(url);
  if (chunksPath !== null && method === 'GET') {
    return json(chunks);
  }
  const documentPath = /^\/api\/v1\/kb\/documents\/([^/]+)$/.exec(url);
  if (documentPath !== null && method === 'DELETE') {
    documents = documents.filter((item) => item.id !== documentPath[1]);
    return new Response(null, { status: 204 });
  }
  if (url === '/api/v1/kb/search' && method === 'POST') {
    const values = JSON.parse(body ?? '{}') as { mode: string };
    return searchAnswer(values.mode);
  }
  throw new Error(`unrouted fetch ${method} ${url}`);
}

beforeEach(() => {
  calls.length = 0;
  datasets = [DATASET];
  documents = [DOCUMENT];
  chunks = CHUNKS;
  searchAnswer = (mode) => json({ mode, tookMillis: 1, hitCount: 0, hits: [] });
  answer = defaultAnswer;
  slots = new Map();
  report = (owner) => {
    let write = slots.get(owner);
    if (write === undefined) {
      write = vi.fn<(answer: Failure | null) => void>();
      slots.set(owner, write);
    }
    return write;
  };
  vi.stubGlobal(
    'fetch',
    vi.fn((input: string | URL, init?: RequestInit) => {
      const url = String(input);
      const method = init?.method ?? 'GET';
      const body = init?.body === undefined ? null : String(init.body);
      calls.push({ url, method, body });
      return Promise.resolve(answer(url, method, body));
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  document
    .querySelectorAll(
      '.ant-modal-root, .ant-drawer-open, .ant-popover, .ant-select-dropdown, .ant-message',
    )
    .forEach((element) => {
      element.remove();
    });
});

function permissions(canManage: boolean): PermissionView {
  return {
    userId: 'u-1',
    tenantId: 't-1',
    platformAdmin: false,
    roles: [],
    actions: canManage ? ['MANAGE_KB'] : [],
    menus: ['kb'],
    buttons: [],
    scopes: {},
  };
}

function renderCard(canManage = true) {
  return render(
    <AntApp>
      <PermissionProvider tenant="t-1" loader={async () => permissions(canManage)}>
        <FailureReporterProvider report={report}>
          <KnowledgeCard />
        </FailureReporterProvider>
      </PermissionProvider>
    </AntApp>,
  );
}

async function openWorkspace(canManage = true) {
  renderCard(canManage);
  await screen.findByText(DOCUMENT.title);
}

function rowFor(text: string): HTMLElement {
  const row = Array.from(document.querySelectorAll('tr')).find((candidate) =>
    candidate.textContent?.includes(text),
  );
  if (row === undefined) {
    throw new Error(`no table row for ${text}`);
  }
  return row;
}

async function confirmPopconfirm() {
  const pop = await waitFor(() => {
    const element = document.querySelector('.ant-popconfirm');
    expect(element).not.toBeNull();
    return element as HTMLElement;
  });
  const user = userEvent.setup();
  await user.click(within(pop).getByRole('button', { name: /^(OK|确\s*定)$/ }));
}

function openImportDrawer() {
  fireEvent.click(screen.getByRole('button', { name: /导入文档$/ }));
}

function textFile(name: string, text: string, size = text.length): File {
  return { name, size, text: async () => text } as unknown as File;
}

describe('the knowledge workspace', () => {
  it('shows the selected active dataset, switches datasets and pages its documents', async () => {
    datasets = [DATASET, SECOND_DATASET];
    documents = [
      DOCUMENT,
      { ...DOCUMENT, id: 'doc-2', datasetId: SECOND_DATASET.id, title: 'Security guide' },
    ];
    const user = userEvent.setup();
    renderCard();

    expect(await screen.findByText(DOCUMENT.title)).toBeTruthy();
    expect(screen.getByText('1 篇文档')).toBeTruthy();
    expect(screen.getByText('TopK 5 · 0.30')).toBeTruthy();
    expect(calls.some((call) => call.url.includes('datasetId=ds-1'))).toBe(true);

    const select = screen.getByRole('combobox', { name: '数据集' });
    fireEvent.mouseDown(select.closest('.ant-select-selector') ?? select);
    await user.click(await screen.findByText('Security'));

    expect(await screen.findByText('Security guide')).toBeTruthy();
    expect(screen.getByText('1 篇文档')).toBeTruthy();
    await waitFor(() => expect(calls.at(-1)?.url).toContain('/api/v1/kb/documents?datasetId=ds-2'));
  });

  it('loads the next page of the selected dataset', async () => {
    documents = Array.from({ length: 11 }, (_, index) => ({
      ...DOCUMENT,
      id: `doc-${index}`,
      title: `Runbook ${index}`,
    }));
    renderCard();
    expect(await screen.findByText('Runbook 0')).toBeTruthy();

    const second = document.querySelector('.ant-pagination-item-2 a');
    if (second === null) {
      throw new Error('page 2 control is missing');
    }
    fireEvent.click(second);

    expect(await screen.findByText('Runbook 10')).toBeTruthy();
    expect(calls.some((call) => call.url.includes('current=2&size=10&datasetId=ds-1'))).toBe(true);
  });

  it('hides management actions from a reader and reports an empty list without a create door', async () => {
    datasets = [];
    renderCard(false);

    expect(await screen.findByText('创建数据集并导入文档后，即可用于 AI 检索问答。')).toBeTruthy();
    expect(screen.queryByRole('button', { name: /创建第一个数据集$/ })).toBeNull();
  });

  it('keeps document deletes and chunk reads available to a reader but hides the management buttons', async () => {
    await openWorkspace(false);

    expect(screen.queryByRole('button', { name: /管理数据集$/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /导入文档$/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /删\s*除/ })).toBeNull();
    expect(screen.getByRole('button', { name: /检索测试$/ })).toBeTruthy();
    expect(within(rowFor(DOCUMENT.title)).getByRole('button', { name: '2' })).toBeTruthy();
  });

  it('reports a refused dataset read instead of treating it as a successful empty list', async () => {
    const base = answer;
    answer = (url, method, body) =>
      url === '/api/v1/kb/datasets' && method === 'GET' ? refusal() : base(url, method, body);
    renderCard();

    await waitFor(() => {
      const reported = slots.get('kb.documents')?.mock.calls.at(-1)?.[0];
      expect(reported?.code).toBe('FORBIDDEN');
    });
  });
});

describe('dataset creation and the import drawer', () => {
  it('creates the first dataset from the empty state and opens import for it', async () => {
    datasets = [];
    const user = userEvent.setup();
    renderCard();

    await user.click(await screen.findByRole('button', { name: /创建第一个数据集$/ }));
    expect(await screen.findByText('新建数据集')).toBeTruthy();
    await user.type(screen.getByLabelText('名称'), 'Runbooks');
    await user.click(screen.getByRole('button', { name: /^保\s*存$/ }));

    await waitFor(() => {
      const create = calls.find(
        (call) => call.url === '/api/v1/kb/datasets' && call.method === 'POST',
      );
      expect(create).toBeDefined();
      expect(JSON.parse(create?.body ?? '{}')).toMatchObject({
        name: 'Runbooks',
        topK: 5,
        scoreThreshold: 0.3,
      });
    });
    expect(await screen.findByText('拖拽文件到此处，或点击选择')).toBeTruthy();
    await waitFor(() =>
      expect(calls.some((call) => call.url.includes('datasetId=ds-new'))).toBe(true),
    );
  });

  it('validates pasted content, posts the ingest and flashes the new document row', async () => {
    const user = userEvent.setup();
    await openWorkspace();
    openImportDrawer();
    await screen.findByText('拖拽文件到此处，或点击选择');

    await user.type(screen.getByLabelText('标题'), 'Runbook two');
    await user.click(screen.getByRole('button', { name: /^导\s*入$/ }));
    await waitFor(() =>
      expect(document.querySelector('.ant-form-item-explain-error')?.textContent).toBe('正文'),
    );
    expect(
      calls.some((call) => call.url === '/api/v1/kb/documents' && call.method === 'POST'),
    ).toBe(false);

    fireEvent.change(screen.getByLabelText('正文'), {
      target: { value: 'Rotate keys every 90 days' },
    });
    expect(await screen.findByText('25 字符')).toBeTruthy();
    expect(screen.getByText(/约 1 个切片/)).toBeTruthy();
    await user.click(screen.getByRole('button', { name: /^导\s*入$/ }));

    await waitFor(() => {
      const ingest = calls.find(
        (call) => call.url === '/api/v1/kb/documents' && call.method === 'POST',
      );
      expect(ingest).toBeDefined();
      expect(JSON.parse(ingest?.body ?? '{}')).toEqual({
        datasetId: 'ds-1',
        title: 'Runbook two',
        sourceType: 'SOP',
        sourceRef: '',
        content: 'Rotate keys every 90 days',
      });
    });
    expect(await screen.findByText('Runbook two')).toBeTruthy();
    expect(await screen.findByText('导入成功，已生成 1 个切片')).toBeTruthy();
    await waitFor(() => {
      const flashed = document.querySelector('.lp-kb-row-flash');
      expect(flashed?.textContent).toContain('Runbook two');
    });
  });

  it('rejects oversized and unsupported files, reads a markdown file and resets it on remove', async () => {
    const user = userEvent.setup();
    await openWorkspace();
    openImportDrawer();
    await screen.findByText('拖拽文件到此处，或点击选择');

    const input = document.querySelector<HTMLInputElement>('input[type="file"]');
    if (input === null) {
      throw new Error('the import drawer has no file input');
    }
    fireEvent.change(input, {
      target: {
        files: [{ name: 'big.txt', size: MAX_FILE_BYTES + 1, text: async () => '' }],
      },
    });
    expect(await screen.findByText('文件不能超过 1 MiB')).toBeTruthy();

    fireEvent.change(input, {
      target: { files: [{ name: 'notes.pdf', size: 10, text: async () => 'x' }] },
    });
    await waitFor(() =>
      expect(document.querySelector('.ant-typography-danger')?.textContent).toContain(
        '支持 .txt / .md，单个文件不超过 1 MiB',
      ),
    );

    const markdown = textFile('runbook.md', '# Runbook\nRestart service', 2048);
    fireEvent.change(input, { target: { files: [markdown] } });
    expect(await screen.findByText('runbook.md · 2.0 KiB')).toBeTruthy();
    expect((screen.getByLabelText('标题') as HTMLInputElement).value).toBe('runbook');
    expect((screen.getByLabelText('来源引用') as HTMLInputElement).value).toBe('runbook.md');
    expect((screen.getByLabelText('正文') as HTMLTextAreaElement).disabled).toBe(true);

    await user.click(screen.getByRole('button', { name: /移\s*除/ }));
    await waitFor(() => expect(screen.queryByText('runbook.md · 2.0 KiB')).toBeNull());
    expect((screen.getByLabelText('标题') as HTMLInputElement).value).toBe('');
    expect((screen.getByLabelText('来源引用') as HTMLInputElement).value).toBe('');

    fireEvent.change(screen.getByLabelText('正文'), { target: { value: 'manual note' } });
    expect(await screen.findByText('11 字符')).toBeTruthy();

    const dropzone = screen.getByRole('button', { name: /拖拽文件到此处/ });
    fireEvent.dragOver(dropzone);
    expect(dropzone.className).toContain('lp-kb-dropzone--active');
    fireEvent.dragLeave(dropzone);
    expect(dropzone.className).not.toContain('lp-kb-dropzone--active');
    fireEvent.drop(dropzone, { dataTransfer: { files: [markdown] } });
    expect(await screen.findByText('runbook.md · 2.0 KiB')).toBeTruthy();

    await user.click(screen.getByRole('button', { name: /^导\s*入$/ }));
    await waitFor(() => {
      const ingest = calls.find(
        (call) => call.url === '/api/v1/kb/documents' && call.method === 'POST',
      );
      expect(ingest).toBeDefined();
      expect(JSON.parse(ingest?.body ?? '{}')).toMatchObject({
        title: 'runbook',
        sourceRef: 'runbook.md',
        content: '# Runbook\nRestart service',
      });
    });
  });

  it('keeps the import drawer open and reports the refusal when ingest fails', async () => {
    const base = answer;
    answer = (url, method, body) =>
      url === '/api/v1/kb/documents' && method === 'POST' ? refusal() : base(url, method, body);
    const user = userEvent.setup();
    await openWorkspace();
    openImportDrawer();
    await screen.findByText('拖拽文件到此处，或点击选择');
    await user.type(screen.getByLabelText('标题'), 'Runbook two');
    fireEvent.change(screen.getByLabelText('正文'), { target: { value: 'body' } });
    await user.click(screen.getByRole('button', { name: /^导\s*入$/ }));

    await waitFor(() => {
      const reported = slots.get('kb.documents-write')?.mock.calls.at(-1)?.[0];
      expect(reported?.code).toBe('FORBIDDEN');
    });
    expect(screen.getByText('拖拽文件到此处，或点击选择')).toBeTruthy();
    expect((screen.getByLabelText('标题') as HTMLInputElement).value).toBe('Runbook two');
  });
});

describe('documents, chunks and retrieval bench', () => {
  it('deletes a document after confirmation and reloads the page', async () => {
    const user = userEvent.setup();
    await openWorkspace();
    await user.click(within(rowFor(DOCUMENT.title)).getByRole('button', { name: /删\s*除/ }));
    await confirmPopconfirm();

    await waitFor(() =>
      expect(
        calls.some((call) => call.url === '/api/v1/kb/documents/doc-1' && call.method === 'DELETE'),
      ).toBe(true),
    );
    expect(await screen.findByText('该数据集还没有文档。')).toBeTruthy();
  });

  it('reports a refused document delete without removing the row', async () => {
    const base = answer;
    answer = (url, method, body) =>
      url.startsWith('/api/v1/kb/documents/') && method === 'DELETE'
        ? refusal()
        : base(url, method, body);
    const user = userEvent.setup();
    await openWorkspace();
    await user.click(within(rowFor(DOCUMENT.title)).getByRole('button', { name: /删\s*除/ }));
    await confirmPopconfirm();

    await waitFor(() => {
      const reported = slots.get('kb.documents-write')?.mock.calls.at(-1)?.[0];
      expect(reported?.code).toBe('FORBIDDEN');
    });
    expect(screen.getByText(DOCUMENT.title)).toBeTruthy();
  });

  it('opens chunks, filters by heading or content and closes the drawer', async () => {
    const user = userEvent.setup();
    await openWorkspace();
    await user.click(within(rowFor(DOCUMENT.title)).getByRole('button', { name: '2' }));

    expect(await screen.findByText('文档切片: Runbook one')).toBeTruthy();
    expect(screen.getByText('Rotate keys')).toBeTruthy();
    expect(screen.getByText('Restore database')).toBeTruthy();

    const search = screen.getByPlaceholderText('搜索切片');
    fireEvent.change(search, { target: { value: 'BACKUP' } });
    expect(screen.queryByText('Rotate keys')).toBeNull();
    expect(screen.getByText('Restore database')).toBeTruthy();

    fireEvent.change(search, { target: { value: 'rotate' } });
    expect(screen.getByText('Rotate keys')).toBeTruthy();
    expect(screen.queryByText('Restore database')).toBeNull();

    fireEvent.change(search, { target: { value: '' } });
    expect(screen.getByText('Restore database')).toBeTruthy();
  });

  it('reports a refused chunk read and leaves the drawer empty', async () => {
    const base = answer;
    answer = (url, method, body) =>
      url.includes('/chunks') && method === 'GET' ? refusal() : base(url, method, body);
    const user = userEvent.setup();
    await openWorkspace();
    await user.click(within(rowFor(DOCUMENT.title)).getByRole('button', { name: '2' }));

    expect(await screen.findByText('没有切片')).toBeTruthy();
    await waitFor(() => {
      const reported = slots.get('kb.documents')?.mock.calls.at(-1)?.[0];
      expect(reported?.code).toBe('FORBIDDEN');
    });
  });

  it('runs the three modes, merges their hits and shows latency or the failure code', async () => {
    const hit = {
      rank: 1,
      documentId: DOCUMENT.id,
      datasetId: DATASET.id,
      title: DOCUMENT.title,
      sourceType: 'SOP',
      heading: 'Recovery',
      content: 'Restore from backup',
      score: 0.4,
      ordinal: 0,
    };
    searchAnswer = (mode) => {
      if (mode === 'VECTOR') {
        return json({
          mode,
          tookMillis: 12,
          hitCount: 1,
          hits: [hit],
        } satisfies KbSearchView);
      }
      if (mode === 'FULLTEXT') {
        return json({
          mode,
          tookMillis: 7,
          hitCount: 1,
          hits: [{ ...hit, score: 0.7 }],
        } satisfies KbSearchView);
      }
      return json({ error: 'search unavailable', code: 'INTERNAL_ERROR' }, 503);
    };
    const user = userEvent.setup();
    await openWorkspace();
    await user.click(screen.getByRole('button', { name: /检索测试$/ }));
    expect(await screen.findByText('试试这些问题')).toBeTruthy();

    const run = screen.getByRole('button', { name: /三\s*种模式对比/ });
    await user.click(run);
    expect(calls.filter((call) => call.url === '/api/v1/kb/search')).toHaveLength(0);

    await user.click(screen.getByRole('button', { name: '如何恢复备份？' }));
    await waitFor(() =>
      expect(calls.filter((call) => call.url === '/api/v1/kb/search')).toHaveLength(3),
    );
    const searches = calls.filter((call) => call.url === '/api/v1/kb/search');
    expect(searches.map((call) => JSON.parse(call.body ?? '{}'))).toEqual([
      { query: '如何恢复备份？', mode: 'VECTOR', topK: 5, datasetId: 'ds-1' },
      { query: '如何恢复备份？', mode: 'FULLTEXT', topK: 5, datasetId: 'ds-1' },
      { query: '如何恢复备份？', mode: 'HYBRID', topK: 5, datasetId: 'ds-1' },
    ]);

    expect(await screen.findByText('Restore from backup')).toBeTruthy();
    expect(screen.getAllByText('12 ms').length).toBeGreaterThan(0);
    expect(screen.getAllByText('7 ms').length).toBeGreaterThan(0);
    expect(screen.getAllByText('INTERNAL_ERROR').length).toBeGreaterThan(0);
    expect(screen.getByText('0.400')).toBeTruthy();
    expect(screen.getByText('0.700')).toBeTruthy();
    const hitRow = rowFor('Restore from backup');
    expect(within(hitRow).getByText('Runbook one · Recovery')).toBeTruthy();
    expect(within(hitRow).getByText('—')).toBeTruthy();

    fireEvent.change(screen.getByLabelText('输入检索问题'), { target: { value: 'rotate keys' } });
    await user.click(screen.getByRole('button', { name: /三\s*种模式对比/ }));
    await waitFor(() =>
      expect(
        calls
          .filter((call) => call.url === '/api/v1/kb/search')
          .slice(-3)
          .map((call) => JSON.parse(call.body ?? '{}').query),
      ).toEqual(['rotate keys', 'rotate keys', 'rotate keys']),
    );
  });

  it('points an empty dataset bench at the import drawer', async () => {
    documents = [];
    const user = userEvent.setup();
    renderCard();
    expect(await screen.findByText('该数据集还没有文档。')).toBeTruthy();
    await user.click(screen.getByRole('button', { name: /检索测试$/ }));
    expect(await screen.findByText('该数据集还没有文档，先导入再检索。')).toBeTruthy();

    const drawer = document.querySelector('.ant-drawer-open');
    if (drawer === null) {
      throw new Error('the bench drawer is not open');
    }
    await user.click(within(drawer as HTMLElement).getByRole('button', { name: /导入文档$/ }));
    expect(await screen.findByText('拖拽文件到此处，或点击选择')).toBeTruthy();
  });
});

describe('dataset management', () => {
  it('edits a dataset, reports a refused update, then saves and archives it', async () => {
    datasets = [DATASET, DEFAULT_DATASET, ARCHIVED_DATASET];
    let refuseUpdate = true;
    const base = answer;
    answer = (url, method, body) =>
      method === 'PUT' && refuseUpdate ? refusal() : base(url, method, body);
    const user = userEvent.setup();
    await openWorkspace();

    await user.click(screen.getByRole('button', { name: /管理数据集$/ }));
    await waitFor(() =>
      expect(document.querySelector('.ant-drawer-title')?.textContent).toBe('管理数据集'),
    );
    expect(within(rowFor('Default')).getByText('启用')).toBeTruthy();
    expect(within(rowFor('Old runbooks')).getByText('已归档')).toBeTruthy();
    expect(
      (within(rowFor('Default')).getByRole('button', { name: '归档数据集' }) as HTMLButtonElement)
        .disabled,
    ).toBe(true);
    expect(
      (
        within(rowFor('Old runbooks')).getByRole('button', {
          name: '归档数据集',
        }) as HTMLButtonElement
      ).disabled,
    ).toBe(true);
    expect(within(rowFor('Operations')).getByText('0.30')).toBeTruthy();

    await user.click(within(rowFor('Operations')).getByRole('button', { name: '编辑数据集' }));
    await waitFor(() =>
      expect(document.querySelector('.ant-modal-title')?.textContent).toBe('编辑数据集'),
    );
    const nameInput = screen.getByLabelText('名称') as HTMLInputElement;
    expect(nameInput.value).toBe('Operations');
    fireEvent.change(nameInput, { target: { value: 'Operations v2' } });
    await user.click(screen.getByRole('button', { name: /^保\s*存$/ }));

    await waitFor(() => {
      const reported = slots.get('kb.documents-write')?.mock.calls.at(-1)?.[0];
      expect(reported?.code).toBe('FORBIDDEN');
    });
    expect(document.querySelector('.ant-modal-title')?.textContent).toBe('编辑数据集');

    refuseUpdate = false;
    await user.click(screen.getByRole('button', { name: /^保\s*存$/ }));
    await waitFor(() => {
      const put = calls.find(
        (call) => call.url === '/api/v1/kb/datasets/ds-1' && call.method === 'PUT',
      );
      expect(put).toBeDefined();
      expect(JSON.parse(put?.body ?? '{}')).toMatchObject({
        name: 'Operations v2',
        description: 'Runbooks',
        topK: 5,
        scoreThreshold: 0.3,
      });
    });
    await waitFor(() => expect(rowFor('Operations v2')).toBeTruthy());

    await user.click(within(rowFor('Operations v2')).getByRole('button', { name: '归档数据集' }));
    await confirmPopconfirm();
    await waitFor(() =>
      expect(
        calls.some((call) => call.url === '/api/v1/kb/datasets/ds-1' && call.method === 'DELETE'),
      ).toBe(true),
    );
    await waitFor(() => expect(within(rowFor('Operations v2')).getByText('已归档')).toBeTruthy());
  });
});

describe('read failure recovery', () => {
  it('keeps the document failure beside the table and clears it on retry', async () => {
    let refused = true;
    const base = answer;
    answer = (url, method, body) => {
      if (url.startsWith('/api/v1/kb/documents?') && method === 'GET' && refused) {
        refused = false;
        return refusal();
      }
      return base(url, method, body);
    };
    const user = userEvent.setup();
    renderCard();

    expect(await screen.findByText('FORBIDDEN')).toBeTruthy();
    await waitFor(() => {
      const reported = slots.get('kb.documents')?.mock.calls.at(-1)?.[0];
      expect(reported?.code).toBe('FORBIDDEN');
    });

    await user.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByText(DOCUMENT.title)).toBeTruthy();
    await waitFor(() => expect(screen.queryByText('FORBIDDEN')).toBeNull());
    expect(slots.get('kb.documents')?.mock.calls.at(-1)?.[0]).toBeNull();
  });
});
