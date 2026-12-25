// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type {
  Failure,
  McpConnectionCategory,
  McpServerBody,
  McpServerView,
  McpToolSyncResult,
} from '../../api/api';
import { t } from '../../i18n/i18n';
import type { MessageKey } from '../../i18n/i18n';

export type EditorValues = {
  mcpServer: {
    name: string;
    description?: string;
    url: string;
    headers?: string;
    enabled: boolean;
    requestTimeoutMillis: number;
  };
};

export type TestNotice = {
  ok: boolean;
  category: McpConnectionCategory;
  toolCount: number | null;
};

export const TEST_CATEGORY_KEYS: Record<McpConnectionCategory, MessageKey> = {
  OK: 'mcp.servers.testCategory.OK',
  AUTH: 'mcp.servers.testCategory.AUTH',
  TIMEOUT: 'mcp.servers.testCategory.TIMEOUT',
  UNREACHABLE: 'mcp.servers.testCategory.UNREACHABLE',
  PROTOCOL: 'mcp.servers.testCategory.PROTOCOL',
  URL_BLOCKED: 'mcp.servers.testCategory.URL_BLOCKED',
  REDIRECT_BLOCKED: 'mcp.servers.testCategory.REDIRECT_BLOCKED',
  RESPONSE_TOO_LARGE: 'mcp.servers.testCategory.RESPONSE_TOO_LARGE',
};

export function emptyEditor(): EditorValues {
  return {
    mcpServer: {
      name: '',
      description: '',
      url: '',
      // Never initialise this from the row: the management API deliberately has no header values.
      headers: '',
      enabled: true,
      requestTimeoutMillis: 30_000,
    },
  };
}

export function editorValues(server: McpServerView): EditorValues {
  return {
    mcpServer: {
      name: server.name,
      description: server.description ?? '',
      url: server.url,
      headers: '',
      enabled: server.enabled,
      requestTimeoutMillis: server.requestTimeoutMillis,
    },
  };
}

export function bodyOf(values: EditorValues['mcpServer']): McpServerBody | Failure {
  const rawHeaders = values.headers?.trim() ?? '';
  let headers: Record<string, string> | null | undefined;
  if (rawHeaders === '') {
    // Omitted on the wire: update preserves the stored encrypted headers.
    headers = undefined;
  } else {
    let parsed: unknown;
    try {
      parsed = JSON.parse(rawHeaders);
    } catch {
      return {
        kind: 'unknown',
        code: null,
        message: { key: 'mcp.servers.headers.invalidJson' },
      };
    }
    if (parsed === null) {
      // null is the explicit "preserve stored headers" spelling; a blank editor omits the field instead.
      headers = null;
    } else if (
      typeof parsed !== 'object' ||
      Array.isArray(parsed) ||
      Object.entries(parsed).some(([key, value]) => key.trim() === '' || typeof value !== 'string')
    ) {
      return {
        kind: 'unknown',
        code: null,
        message: { key: 'mcp.servers.headers.invalidObject' },
      };
    } else {
      headers = parsed as Record<string, string>;
    }
  }
  return {
    name: values.name.trim(),
    description: values.description?.trim() || null,
    url: values.url.trim(),
    ...(headers === undefined ? {} : { headers }),
    enabled: values.enabled,
    requestTimeoutMillis: values.requestTimeoutMillis,
  };
}

export function withEnabled(server: McpServerView, enabled: boolean): McpServerBody {
  return {
    name: server.name,
    description: server.description,
    url: server.url,
    // Full mutable update; omission preserves headers and never echoes a secret.
    enabled,
    requestTimeoutMillis: server.requestTimeoutMillis,
  };
}

export function hostOf(url: string): string {
  try {
    return new URL(url).host;
  } catch {
    return url;
  }
}

export function syncSummary(result: McpToolSyncResult): string {
  const added = result.added ?? result.addedCount ?? result.newCount;
  const changed = result.changed ?? result.changedCount ?? result.definitionChangedCount;
  const pending = result.pendingCount ?? result.pendingReviewCount;
  const missing = result.missing ?? result.missingCount;
  const total = result.total ?? result.totalCount ?? result.toolCount;
  if (
    [added, changed, pending, missing, total].every(
      (value) => value === undefined || value === null,
    )
  ) {
    return t('mcp.servers.syncOk');
  }
  const shown = (value: number | null | undefined) =>
    value === null || value === undefined ? '—' : value;
  return t('mcp.servers.syncSummary', {
    added: shown(added),
    changed: shown(changed),
    pending: shown(pending),
    missing: shown(missing),
    total: shown(total),
  });
}
