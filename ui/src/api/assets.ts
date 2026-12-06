/**
 * SSH assets: the seventh screen.
 *
 * <p>The secret only travels in. No type below has a field for it on the way back, which is the structural
 * half of "the console never echoes a credential"; the controller's view record is the other half. The file
 * manager reads and writes with the same rule: bytes travel, and only digests come back in the ledger.
 */

import { checkRecord, requestBody } from './contract';
import {
  DEFAULT_PAGE_SIZE,
  answered,
  call,
  classify,
  isFailure,
  jsonOrFail,
  pageUrl,
  noContent,
  post,
  takeCsrfKey,
  write,
  type Failure,
  type Page,
  withQuery,
} from './core';
import type { ApiCallPath } from './routes';

export type AssetAuthType = 'PASSWORD' | 'KEY';

export interface AssetView {
  id: string;
  name: string;
  host: string;
  port: number;
  username: string;
  authType: AssetAuthType;
  /** null is the first-contact state: no probe has pinned one yet. */
  hostKeyFingerprint: string | null;
  remark: string | null;
  createdAtEpochMillis: number;
  updatedAtEpochMillis: number;
}

/** Omitting password/privateKey on an update means "keep the stored credential". */
export interface AssetWrite {
  name: string;
  host: string;
  port: number;
  username: string;
  password?: string;
  privateKey?: string;
  passphrase?: string;
  remark?: string;
}

export interface ProbeAnswer {
  hostKeyFingerprint: string;
  pinnedNow: boolean;
}

export async function listAssets(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
  query?: string,
): Promise<Page<AssetView> | Failure> {
  const response = await call(withQuery(pageUrl('/api/v1/assets', current, size), query));
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const parsed = await jsonOrFail(response);
  if (isFailure(parsed)) {
    return parsed;
  }
  const page = parsed as Page<AssetView>;
  return {
    ...page,
    records: page.records.map((item) => checkRecord<AssetView>('AssetView', item)),
  };
}

/**
 * One asset by id. The list is the roster; this is the read a deep link (`#/assets/<id>/...`) uses, so a
 * hand-over link does not have to scan the tenant's assets first.
 */
export async function readAsset(id: string): Promise<AssetView | Failure> {
  const response = await call(`/api/v1/assets/${id}` as ApiCallPath);
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return checkRecord<AssetView>('AssetView', body);
}

export async function createAsset(request: AssetWrite): Promise<AssetView | Failure> {
  const response = await write('POST', '/api/v1/assets', requestBody('CreateAsset', request));
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return checkRecord<AssetView>('AssetView', body);
}

export async function updateAsset(id: string, request: AssetWrite): Promise<AssetView | Failure> {
  const response = await write('PUT', `/api/v1/assets/${id}`, requestBody('UpdateAsset', request));
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return checkRecord<AssetView>('AssetView', body);
}

export async function deleteAsset(id: string): Promise<true | Failure> {
  return noContent(await write('DELETE', `/api/v1/assets/${id}`));
}

/** Connects and authenticates without a shell; the first success pins the host key. */
export async function probeAsset(id: string): Promise<ProbeAnswer | Failure> {
  const response = await write('POST', `/api/v1/assets/${id}/probe`);
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return body as ProbeAnswer;
}

/** Forgets the pin so the next probe may pin a new key; the old value stays in the audit chain. */
export async function resetAssetHostKey(id: string): Promise<true | Failure> {
  return noContent(await write('POST', `/api/v1/assets/${id}/host-key/reset`));
}

export interface TerminalTicketAnswer {
  ticket: string;
  expiresAtEpochMillis: number;
  wsPath: string;
}

/**
 * Mints the one-time ticket the terminal socket presents. It is a write (CSRF-protected) even though it
 * changes nothing an operator can read back: without it, a cross-site page could open a socket with the
 * session cookie alone.
 */
export async function terminalTicket(id: string): Promise<TerminalTicketAnswer | Failure> {
  const response = await write('POST', `/api/v1/assets/${id}/terminal-ticket`);
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return body as TerminalTicketAnswer;
}

/**
 * The read half of the asset file manager (T198). Paths are absolute POSIX paths on the SSH account's own
 * filesystem; the control plane normalises them and refuses a relative one, so this side never guesses where
 * the SFTP subsystem's working directory is.
 */
export type AssetFileType = 'FILE' | 'DIR' | 'LINK' | 'OTHER';

export interface AssetFileEntry {
  name: string;
  type: AssetFileType;
  size: number;
  mtimeEpochMillis: number | null;
  mode: string | null;
  owner: string | null;
  group: string | null;
  /** The target text for a LINK, shown and never followed. */
  link: string | null;
  editable: boolean;
}

export interface AssetListing {
  path: string;
  parent: string | null;
  entries: AssetFileEntry[];
}

export interface AssetTextFile {
  path: string;
  content: string;
  sha256: string;
  size: number;
  mode: string | null;
  mtimeEpochMillis: number | null;
  owner: string | null;
  group: string | null;
}

export async function listAssetFiles(
  assetId: string,
  path: string,
): Promise<AssetListing | Failure> {
  const response = await call(`/api/v1/assets/${assetId}/files?path=${encodeURIComponent(path)}`);
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return body as AssetListing;
}

export async function readAssetFileText(
  assetId: string,
  path: string,
): Promise<AssetTextFile | Failure> {
  const response = await call(
    `/api/v1/assets/${assetId}/files/text?path=${encodeURIComponent(path)}`,
  );
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return body as AssetTextFile;
}

/** Bytes, not JSON: the caller turns them into a download and can compare the digest with the header. */
export async function downloadAssetFile(
  assetId: string,
  path: string,
): Promise<{ blob: Blob; filename: string; sha256: string | null } | Failure> {
  const response = await call(
    `/api/v1/assets/${assetId}/files/content?path=${encodeURIComponent(path)}`,
    undefined,
    { timeoutMillis: 0 },
  );
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const disposition = response.headers.get('Content-Disposition') ?? '';
  const named = /filename="([^"]+)"/.exec(disposition);
  const fallback =
    path
      .split('/')
      .filter((part) => part.length > 0)
      .pop() ?? 'download';
  return {
    blob: await response.blob(),
    filename: named?.[1] ?? fallback,
    sha256: response.headers.get('X-File-Sha256'),
  };
}

/** What a write left on the host: the path, its new size and digest. */
export interface AssetWritten {
  path: string;
  size: number;
  sha256: string;
}

export async function writeAssetFileText(
  assetId: string,
  path: string,
  content: string,
  expectedSha256: string,
): Promise<AssetWritten | Failure> {
  const response = await write(
    'PUT',
    `/api/v1/assets/${assetId}/files/text`,
    requestBody('WriteText', { path, content, expectedSha256 }),
  );
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return body as AssetWritten;
}

/** Multipart: the browser sets the boundary, so no Content-Type header here. */
export async function uploadAssetFile(
  assetId: string,
  path: string,
  file: File,
  replace: boolean,
): Promise<AssetWritten | Failure> {
  const key = await takeCsrfKey();
  if (isFailure(key)) {
    return key;
  }
  const form = new FormData();
  form.append('file', file);
  const query = `path=${encodeURIComponent(path)}&replace=${replace}`;
  const response = await call(
    `/api/v1/assets/${assetId}/files?${query}`,
    {
      method: 'POST',
      headers: { [key.headerName]: key.token },
      body: form,
    },
    { timeoutMillis: 0 },
  );
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return body as AssetWritten;
}

/** What an extraction landed: the files it uploaded and the bytes they carried. */
export interface AssetExtractReport {
  files: number;
  bytes: number;
}

/** Synchronous: an archive may move hundreds of megabytes, so the 15-second read deadline does not apply. */
export async function extractAssetFile(
  assetId: string,
  path: string,
  targetPath: string,
  replace: boolean,
): Promise<AssetExtractReport | Failure> {
  const response = await post(
    `/api/v1/assets/${assetId}/files/extract`,
    requestBody('Extract', { path, targetPath, replace }),
    { timeoutMillis: 0 },
  );
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return body as AssetExtractReport;
}

/** Selected remote entries into one zip beside them; synchronous for the same reason as extraction. */
export async function compressAssetFiles(
  assetId: string,
  paths: string[],
  targetPath: string,
  replace: boolean,
): Promise<AssetWritten | Failure> {
  const response = await post(
    `/api/v1/assets/${assetId}/files/compress`,
    requestBody('Compress', { paths, targetPath, replace }),
    { timeoutMillis: 0 },
  );
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return body as AssetWritten;
}

export async function mkdirAssetDirectory(assetId: string, path: string): Promise<true | Failure> {
  return noContent(
    await write('POST', `/api/v1/assets/${assetId}/files/mkdir`, requestBody('Mkdir', { path })),
  );
}

export async function renameAssetEntry(
  assetId: string,
  path: string,
  newName: string,
): Promise<true | Failure> {
  return noContent(
    await write(
      'POST',
      `/api/v1/assets/${assetId}/files/rename`,
      requestBody('Rename', { path, newName }),
    ),
  );
}

/** The mode is the four-digit octal string the listing reports; 0000-0777 excludes setuid/setgid/sticky. */
export async function chmodAssetEntry(
  assetId: string,
  path: string,
  mode: string,
): Promise<true | Failure> {
  return noContent(
    await write(
      'POST',
      `/api/v1/assets/${assetId}/files/chmod`,
      requestBody('Chmod', { path, mode }),
    ),
  );
}

export async function deleteAssetEntry(
  assetId: string,
  path: string,
  recursive: boolean,
): Promise<true | Failure> {
  return noContent(
    await write(
      'DELETE',
      `/api/v1/assets/${assetId}/files?path=${encodeURIComponent(path)}&recursive=${recursive}`,
    ),
  );
}
