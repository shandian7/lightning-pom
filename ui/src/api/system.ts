// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/** The platform-admin console: backups, certificates, installation info/settings and upgrade prechecks. */
import {
  answered,
  call,
  classify,
  isFailure,
  jsonOrFail,
  noContent,
  post,
  write,
  type Failure,
} from './core';
import { requestBody } from './contract';

export interface SystemBackup {
  id: string;
  formatVersion: number;
  createdAtEpochMillis: number;
  sizeBytes: number;
  sha256: string;
  offsite: boolean;
  status: 'READY' | 'RESTORE_STAGED' | 'FAILED';
  createdBy: string;
  note: string | null;
}

export interface SystemCertificate {
  id: string;
  name: string;
  purpose: string;
  notBefore: string;
  notAfter: string;
  fingerprint: string;
  expiry: 'VALID' | 'EXPIRING_SOON' | 'EXPIRED';
  certificatePem: string;
  enabled: boolean;
  createdBy: string;
  /** The certificate view is returned unwrapped, so its Instant travels as an ISO-8601 string. */
  createdAt: string;
}

export interface SystemInfo {
  version: string;
  database: string;
  instance: string;
}

async function body<T>(response: Response | Failure): Promise<T | Failure> {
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
  return parsed as T;
}

export async function systemInfo(): Promise<SystemInfo | Failure> {
  return body<SystemInfo>(await call('/api/v1/system/info'));
}

export async function systemConfig(): Promise<Record<string, string> | Failure> {
  return body<Record<string, string>>(await call('/api/v1/system/config'));
}

export async function updateSystemConfig(
  values: Record<string, string>,
): Promise<Record<string, string> | Failure> {
  return body<Record<string, string>>(
    await write('PUT', '/api/v1/system/config', requestBody('UpdateConfigBody', { values })),
  );
}

export async function listBackups(): Promise<SystemBackup[] | Failure> {
  return body<SystemBackup[]>(await call('/api/v1/system/backups'));
}

export async function createBackup(note: string): Promise<SystemBackup | Failure> {
  return body<SystemBackup>(
    await post('/api/v1/system/backups', requestBody('CreateBackupBody', { note })),
  );
}

export async function deleteBackup(id: string): Promise<true | Failure> {
  return noContent(await write('DELETE', `/api/v1/system/backups/${id}`));
}

export async function restoreBackup(
  id: string,
): Promise<{ id: string; restartRequired: boolean } | Failure> {
  return body<{ id: string; restartRequired: boolean }>(
    await post(`/api/v1/system/backups/${id}/restore`, {}),
  );
}

export async function listCertificates(): Promise<SystemCertificate[] | Failure> {
  return body<SystemCertificate[]>(await call('/api/v1/system/certificates'));
}

export async function createCertificate(bodyValue: {
  name: string;
  purpose: string;
  certificatePem: string;
  privateKeyPem: string;
}): Promise<SystemCertificate | Failure> {
  return body<SystemCertificate>(
    await post('/api/v1/system/certificates', requestBody('CreateCertificateBody', bodyValue)),
  );
}

export async function deleteCertificate(id: string): Promise<true | Failure> {
  return noContent(await write('DELETE', `/api/v1/system/certificates/${id}`));
}
