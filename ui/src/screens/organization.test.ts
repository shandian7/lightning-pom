// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  createTenant,
  createUser,
  grantMembership,
  isFailure,
  listFormerMembers,
  listMembers,
  listOwnTenants,
  resetMemberPassword,
  revokeMembership,
  selectTenant,
  setAccountStatus,
} from '../api/api';

/**
 * The sixth screen is the first reader of eleven routes the control plane already delivered. These tests
 * hold the parts of that contract the console can get wrong on its own: a 204 has no body to parse,
 * a refused write still carries its machine code, and the field names are the ones the controller's
 * records declare rather than the ones a UI might invent.
 */

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

function empty(status: number): Response {
  return new Response(null, { status });
}

let fetchMock: ReturnType<typeof vi.fn>;

beforeEach(() => {
  fetchMock = vi.fn();
  vi.stubGlobal('fetch', fetchMock);
});

afterEach(() => {
  vi.unstubAllGlobals();
});

/** Every write takes a fresh CSRF key first, so the request under test is the second call. */
function writeCall(): [string, RequestInit] {
  const calls = fetchMock.mock.calls as [string, RequestInit][];
  const written = calls[1];
  if (written === undefined) {
    expect.fail('the write must reach fetch after the CSRF read');
  }
  return written;
}

function csrfThen(answer: Response): void {
  fetchMock
    .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
    .mockResolvedValueOnce(answer);
}

describe('writes that answer 204', () => {
  it('treats an empty 204 as success instead of parsing a body that is not there', async () => {
    csrfThen(empty(204));

    const answer = await grantMembership({ userId: 'user-1' }, ['OBSERVER']);

    expect(answer).toBe(true);
    const [path, init] = writeCall();
    expect(path).toBe('/api/v1/tenants/members');
    expect(init.method).toBe('POST');
    expect(JSON.parse(init.body as string)).toEqual({ userId: 'user-1', roles: ['OBSERVER'] });
  });

  it('keeps the refusal code when an OWNER-only write is answered 403', async () => {
    csrfThen(answered(403, { error: 'principal may not MANAGE_MEMBERSHIP', code: 'FORBIDDEN' }));

    const answer = await revokeMembership('user-1', ['OBSERVER']);

    if (answer === true) {
      expect.fail('a 403 is not a successful write');
      return;
    }
    expect(answer.code).toBe('FORBIDDEN');
    expect(answer.kind).toBe('forbidden');
    expect(answer.detail).toEqual({ key: 'failure.forbidden' });
  });
});

describe('the shape the controllers read', () => {
  it('switches a tenant with the field named tenant, not an invented tenantId', async () => {
    csrfThen(answered(200, { tenant: 't-2', roles: ['OPERATOR'], current: true }));

    const answer = await selectTenant('t-2');

    expect(isFailure(answer)).toBe(false);
    const [path, init] = writeCall();
    expect(path).toBe('/api/v1/tenants/select');
    expect(JSON.parse(init.body as string)).toEqual({ tenant: 't-2' });
  });

  it('sends suspend and reinstate to two different routes', async () => {
    csrfThen(empty(204));
    expect(await setAccountStatus('user-1', false)).toBe(true);
    expect(writeCall()[0]).toBe('/api/v1/users/disable');

    fetchMock.mockClear();
    csrfThen(empty(204));
    expect(await setAccountStatus('user-1', true)).toBe(true);
    expect(writeCall()[0]).toBe('/api/v1/users/enable');
  });

  it('grants by login name to an account whose id this tenant has never been shown', async () => {
    csrfThen(empty(204));

    expect(await grantMembership({ loginName: 'owner-of-another-tenant' }, ['OBSERVER'])).toBe(
      true,
    );

    expect(JSON.parse(writeCall()[1].body as string)).toEqual({
      loginName: 'owner-of-another-tenant',
      roles: ['OBSERVER'],
    });
  });

  it('carries the role list unchanged to grant and to revoke', async () => {
    csrfThen(empty(204));
    await grantMembership({ userId: 'user-1' }, ['OWNER', 'OBSERVER']);
    expect(JSON.parse(writeCall()[1].body as string)).toEqual({
      userId: 'user-1',
      roles: ['OWNER', 'OBSERVER'],
    });

    fetchMock.mockClear();
    csrfThen(empty(204));
    expect(await revokeMembership('user-1', ['OWNER'])).toBe(true);
    expect(writeCall()[0]).toBe('/api/v1/tenants/members/revoke');
    expect(JSON.parse(writeCall()[1].body as string)).toEqual({
      userId: 'user-1',
      roles: ['OWNER'],
    });
  });

  it('sends the new password only in the request, never asking for an echo', async () => {
    csrfThen(empty(204));

    expect(await resetMemberPassword('user-1', 'first-secret')).toBe(true);

    expect(writeCall()[0]).toBe('/api/v1/users/password/reset');
    expect(JSON.parse(writeCall()[1].body as string)).toEqual({
      userId: 'user-1',
      password: 'first-secret',
    });
  });

  it('reads the identity fields out of the 201 body of a created account', async () => {
    const created = {
      id: 'u-9',
      loginName: 'new-operator',
      displayName: 'New operator',
      roles: ['OPERATOR'],
    };
    csrfThen(answered(201, created));

    const answer = await createUser({
      loginName: 'new-operator',
      displayName: 'New operator',
      password: 'first-secret',
      roles: ['OPERATOR'],
    });

    expect(isFailure(answer)).toBe(false);
    if (isFailure(answer)) {
      return;
    }
    expect(answer.id).toBe('u-9');
    expect(answer.roles).toEqual(['OPERATOR']);
  });

  it('founding a tenant answers the new id without claiming the session moved', async () => {
    csrfThen(answered(200, { tenant: 't-3', roles: ['OWNER'], current: false }));

    const answer = await createTenant('Delivery team one');

    expect(isFailure(answer)).toBe(false);
    if (isFailure(answer)) {
      return;
    }
    expect(answer.current).toBe(false);
    expect(answer.tenant).toBe('t-3');
  });
});

describe('the three reads', () => {
  it('reads the roster and the former members from their own routes', async () => {
    fetchMock
      .mockResolvedValueOnce(
        answered(200, {
          records: [
            {
              id: 'u-1',
              loginName: 'owner',
              displayName: 'Owner',
              roles: ['OWNER'],
              status: 'ACTIVE',
              passwordChangeRequired: false,
              mfaEnrolled: false,
            },
          ],
          truncated: false,
        }),
      )
      .mockResolvedValueOnce(answered(200, { members: [], complete: true, eventsRead: 3 }));

    const roster = await listMembers();
    const former = await listFormerMembers();

    expect(isFailure(roster)).toBe(false);
    expect(isFailure(former)).toBe(false);
    expect((fetchMock.mock.calls[0] as [string])[0]).toBe('/api/v1/tenants/members');
    expect((fetchMock.mock.calls[1] as [string])[0]).toBe('/api/v1/tenants/members/former');
    if (!isFailure(former)) {
      expect(former.complete).toBe(true);
      expect(former.eventsRead).toBe(3);
    }
  });

  it('keeps a null display name as a fact about the bootstrap tenant', async () => {
    fetchMock.mockResolvedValueOnce(
      answered(200, {
        records: [
          { tenant: 't-1', displayName: null, roles: ['OWNER'], current: true, status: 'ACTIVE' },
        ],
        truncated: false,
      }),
    );

    const answer = await listOwnTenants();

    expect(isFailure(answer)).toBe(false);
    if (isFailure(answer)) {
      return;
    }
    expect(answer.records[0]?.displayName).toBeNull();
    expect(answer.records[0]?.current).toBe(true);
  });
});
