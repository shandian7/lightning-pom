// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { Agent } from './agents';
import type { AssetView } from './assets';
import type { ScriptView } from './scripts';
import type {
  TenantOption,
  Member,
  CreatedInvitation,
  Invitation,
  MemberRolesView,
  OperatorSession,
  RoleView,
  TenantView,
} from './tenants';
import type { MenuView, PermissionView } from './permissions';
import type { AlertChannelView, AlertRuleView } from './alerts';
import type { ExecAccepted, PullAccepted, RegistryView } from './docker';
import type { MfaEnrollment, MfaStatus, OidcBindStart } from './me';
import type { LoginTenant, LoginTenantsView, OidcStatus, Principal } from './session';
import type { SwarmServiceUpserted } from './swarm';
import type { TenantVariableView } from './variables';
import { API_RECORD_FIELDS, API_RECORD_TYPES } from './api-contract.generated';
import type { ApiRequestField, ApiRequestRecord } from './routes';

/**
 * Extended by the audit-remediation batch of 2026-11-20, the generated module names every
 * controller record's fields; this file is where the two directions meet.
 *
 * <p>Compile time: each {@code Equal} line fails when a hand-written interface and the control plane's
 * record disagree in either direction. That is what turns a backend rename into a red build instead of
 * an {@code undefined} on screen. Every response record the console runtime-checks through
 * {@link checkRecord} carries a witness here (27 pairs), so the compile-time and runtime surfaces cover
 * the same set. Nullability stays hand-written on purpose - Java records do not say which references are
 * nullable, and generating {@code string | null} for everything would make every consumer handle a null
 * it never sees.
 *
 * <p>Runtime: {@link checkRecord} checks the fields the generated module names. Development throws (the
 * failure is at the developer's feet); production reports and continues with the body, and the console's
 * ErrorBoundary keeps a missing field from taking the whole page down.
 */
type Equal<A extends string, B extends string> = [A] extends [B]
  ? [B] extends [A]
    ? true
    : false
  : false;

const agentFields: Equal<keyof Agent & string, (typeof API_RECORD_FIELDS)['AgentView'][number]> =
  true;
const assetFields: Equal<
  keyof AssetView & string,
  (typeof API_RECORD_FIELDS)['AssetView'][number]
> = true;
const scriptFields: Equal<
  keyof ScriptView & string,
  (typeof API_RECORD_FIELDS)['ScriptView'][number]
> = true;
const tenantFields: Equal<
  keyof TenantOption & string,
  (typeof API_RECORD_FIELDS)['TenantOption'][number]
> = true;
const memberFields: Equal<keyof Member & string, (typeof API_RECORD_FIELDS)['MemberView'][number]> =
  true;
const permissionFields: Equal<
  keyof PermissionView & string,
  (typeof API_RECORD_FIELDS)['PermissionView'][number]
> = true;
const menuFields: Equal<keyof MenuView & string, (typeof API_RECORD_FIELDS)['MenuView'][number]> =
  true;
const createdInvitationFields: Equal<
  keyof CreatedInvitation & string,
  (typeof API_RECORD_FIELDS)['InvitationCreated'][number]
> = true;
const alertChannelFields: Equal<
  keyof AlertChannelView & string,
  (typeof API_RECORD_FIELDS)['ChannelView'][number]
> = true;
const alertRuleFields: Equal<
  keyof AlertRuleView & string,
  (typeof API_RECORD_FIELDS)['RuleView'][number]
> = true;
const execAcceptedFields: Equal<
  keyof ExecAccepted & string,
  (typeof API_RECORD_FIELDS)['ExecAccepted'][number]
> = true;
const pullAcceptedFields: Equal<
  keyof PullAccepted & string,
  (typeof API_RECORD_FIELDS)['PullAccepted'][number]
> = true;
const registryFields: Equal<
  keyof RegistryView & string,
  (typeof API_RECORD_FIELDS)['RegistryView'][number]
> = true;
const invitationFields: Equal<
  keyof Invitation & string,
  (typeof API_RECORD_FIELDS)['InvitationView'][number]
> = true;
const memberRolesFields: Equal<
  keyof MemberRolesView & string,
  (typeof API_RECORD_FIELDS)['MemberRolesView'][number]
> = true;
const operatorSessionFields: Equal<
  keyof OperatorSession & string,
  (typeof API_RECORD_FIELDS)['SessionView'][number]
> = true;
const roleFields: Equal<
  keyof RoleView & string,
  (typeof API_RECORD_FIELDS)['RoleDefinitionView'][number]
> = true;
const tenantViewFields: Equal<
  keyof TenantView & string,
  (typeof API_RECORD_FIELDS)['TenantView'][number]
> = true;
const mfaEnrollmentFields: Equal<
  keyof MfaEnrollment & string,
  (typeof API_RECORD_FIELDS)['MfaEnrollmentView'][number]
> = true;
const mfaStatusFields: Equal<
  keyof MfaStatus & string,
  (typeof API_RECORD_FIELDS)['MfaStatusView'][number]
> = true;
const oidcBindStartFields: Equal<
  keyof OidcBindStart & string,
  (typeof API_RECORD_FIELDS)['BindStart'][number]
> = true;
const oidcStatusFields: Equal<
  keyof OidcStatus & string,
  (typeof API_RECORD_FIELDS)['StatusView'][number]
> = true;
const loginTenantFields: Equal<
  keyof LoginTenant & string,
  (typeof API_RECORD_FIELDS)['LoginTenantView'][number]
> = true;
const loginTenantsFields: Equal<
  keyof LoginTenantsView & string,
  (typeof API_RECORD_FIELDS)['LoginTenantsView'][number]
> = true;
const principalFields: Equal<
  keyof Principal & string,
  (typeof API_RECORD_FIELDS)['OperatorView'][number]
> = true;
const swarmUpsertedFields: Equal<
  keyof SwarmServiceUpserted & string,
  (typeof API_RECORD_FIELDS)['ServiceUpsertedView'][number]
> = true;
const tenantVariableFields: Equal<
  keyof TenantVariableView & string,
  (typeof API_RECORD_FIELDS)['TenantVariableView'][number]
> = true;

// Referenced so noUnusedLocals stays honest: these are assertions, not values.
void [
  agentFields,
  assetFields,
  scriptFields,
  tenantFields,
  memberFields,
  permissionFields,
  menuFields,
  createdInvitationFields,
  alertChannelFields,
  alertRuleFields,
  execAcceptedFields,
  pullAcceptedFields,
  registryFields,
  invitationFields,
  memberRolesFields,
  operatorSessionFields,
  roleFields,
  tenantViewFields,
  mfaEnrollmentFields,
  mfaStatusFields,
  oidcBindStartFields,
  oidcStatusFields,
  loginTenantFields,
  loginTenantsFields,
  principalFields,
  swarmUpsertedFields,
  tenantVariableFields,
];

/**
 * The request-side counterpart of {@link checkRecord}: the generated module names the fields each
 * controller record reads, so a misspelled JSON key is a compile error at the call site instead of a
 * value the server quietly ignores. Fields are optional because the console sends only the ones the
 * operator filled in; what matters is that no key outside the generated set is accepted.
 */
export type RequestBody<K extends ApiRequestRecord> = Partial<Record<ApiRequestField<K>, unknown>>;

export function requestBody<K extends ApiRequestRecord>(
  _record: K,
  body: RequestBody<K>,
): RequestBody<K> {
  return body;
}

export function checkRecord<T>(record: keyof typeof API_RECORD_FIELDS, value: unknown): T {
  if (typeof value !== 'object' || value === null) {
    return report(
      record,
      [`expected an object, got ${value === null ? 'null' : typeof value}`],
      value,
    );
  }
  const fields = API_RECORD_FIELDS[record] as readonly string[];
  const types = API_RECORD_TYPES[record] as Record<string, string>;
  const body = value as Record<string, unknown>;
  const problems: string[] = [];
  for (const field of fields) {
    if (!(field in body)) {
      problems.push(`missing '${field}'`);
      continue;
    }
    const problem = typeProblem(types[field] ?? 'unknown', body[field]);
    if (problem !== null) {
      problems.push(`'${field}' ${problem}`);
    }
  }
  if (problems.length > 0) {
    return report(record, problems, value);
  }
  return value as T;
}

/** A null passes any tag: nullability is hand-written on the interfaces, not generated. */
function typeProblem(tag: string, value: unknown): string | null {
  if (value === null || tag === 'unknown') {
    return null;
  }
  switch (tag) {
    case 'string':
      return typeof value === 'string' ? null : `expected a string, got ${typeof value}`;
    case 'number':
      return typeof value === 'number' ? null : `expected a number, got ${typeof value}`;
    case 'boolean':
      return typeof value === 'boolean' ? null : `expected a boolean, got ${typeof value}`;
    case 'array':
      return Array.isArray(value) ? null : 'expected an array';
    case 'object':
      return typeof value === 'object' ? null : 'expected an object';
    default:
      return null;
  }
}

function report<T>(record: string, problems: readonly string[], value: unknown): T {
  const message = `the ${record} answer does not match the generated contract: ${problems.join(', ')}`;
  if (import.meta.env.DEV) {
    throw new Error(message);
  }
  // Production: report through the console, then let the screen render what did arrive. Throwing here
  // would turn a field rename into a blank page, which is the failure this guard is meant to soften.
  console.error('[lightningpom-contract]', message);
  return value as T;
}
