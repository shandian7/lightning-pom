// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  acceptInvitation,
  dispatchCommand,
  evictSession,
  isFailure,
  listOwnTenants,
  pullFile,
  readLoginTenants,
  readSession,
  runScript,
  signIn,
  signOut,
  takeCsrfKey,
  uploadAssetFile,
  verifyMfaCode,
} from './api';

/**
 * The four behaviors the README calls the contract's traps, driven against a mocked fetch so the
 * classification, the CSRF recovery and the unanswered-call boundary are asserted rather than
 * believed. What these tests do not cover is the server: the routes' own behavior is the contract's,
 * proven on the control plane's side.
 */

const PRINCIPAL = {
  id: 'op-1',
  tenant: 't-1',
  roles: ['ADMIN'],
  passwordChangeRequired: false,
  mfaEnrolled: false,
  mfaEnrollmentRequired: false,
  mfaVerifyRequired: false,
  displayName: 'Lightning 操作员',
};

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

let fetchMock: ReturnType<typeof vi.fn>;

beforeEach(() => {
  fetchMock = vi.fn();
  vi.stubGlobal('fetch', fetchMock);
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('the call boundary', () => {
  it('reads the public configured tenant choices from the login route', async () => {
    fetchMock.mockResolvedValueOnce(
      answered(200, {
        tenants: [{ tenant: 'tenant-a', displayName: 'Tenant A', standalone: false }],
      }),
    );

    const answer = await readLoginTenants();

    expect(answer).toEqual({
      tenants: [{ tenant: 'tenant-a', displayName: 'Tenant A', standalone: false }],
    });
    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/login/tenants');
  });

  it('puts a tenant search on the first query parameter when the page defaults are omitted', async () => {
    fetchMock.mockResolvedValueOnce(
      answered(200, { records: [], total: 0, size: 10, current: 1, pages: 0 }),
    );

    await listOwnTenants(1, 10, 'prod & qa');

    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/tenants?q=prod%20%26%20qa');
  });

  it('classifies a call that got no answer at all as unreachable', async () => {
    fetchMock.mockRejectedValueOnce(new TypeError('connection refused'));

    const answer = await readSession();

    expect(isFailure(answer)).toBe(true);
    if (!isFailure(answer)) {
      return;
    }
    expect(answer.kind).toBe('unreachable');
    expect(answer.code).toBeNull();
    // The localized sentence leads (detail); the browser's own words are the raw evidence behind it.
    expect(answer.message).toEqual({ text: 'connection refused' });
    expect(answer.detail).toEqual({ key: 'failure.unreachable' });
  });

  it('sends the session cookie with every request', async () => {
    fetchMock.mockResolvedValueOnce(new Response(JSON.stringify(PRINCIPAL), { status: 200 }));

    await readSession();

    const firstCall = fetchMock.mock.calls[0] as [string, RequestInit | undefined];
    expect((firstCall[1] as RequestInit).credentials).toBe('same-origin');
  });

  it('hands a read an abort signal so it cannot hang forever', async () => {
    fetchMock.mockResolvedValueOnce(new Response(JSON.stringify(PRINCIPAL), { status: 200 }));

    await readSession();

    const firstCall = fetchMock.mock.calls[0] as [string, RequestInit | undefined];
    expect((firstCall[1] as RequestInit).signal).toBeInstanceOf(AbortSignal);
  });

  it('reports a timed-out read as the same unreachable answer', async () => {
    fetchMock.mockRejectedValueOnce(new DOMException('the operation timed out', 'TimeoutError'));

    const answer = await readSession();

    expect(isFailure(answer)).toBe(true);
    if (!isFailure(answer)) {
      return;
    }
    expect(answer.kind).toBe('unreachable');
    expect(answer.message).toEqual({ key: 'failure.unreachable' });
    // The detail is a catalogue sentence now, so the operator's language decides the wording.
    expect(answer.detail).toEqual({ key: 'failure.timeoutDetail', params: { timeout: '15000' } });
  });

  it('does not time out a download, which is allowed to take its time', async () => {
    fetchMock.mockResolvedValueOnce(
      // A byte body rather than a Blob: jsdom's Blob has no stream() for undici's Response to read, which is an
      // environment mismatch rather than anything the download path does. The assertion is about the signal.
      new Response(new Uint8Array([98, 121, 116, 101, 115]), {
        status: 200,
        headers: { 'Content-Disposition': 'attachment; filename="a.bin"' },
      }),
    );

    await pullFile('agent-1', 'root', 'a.bin');

    const firstCall = fetchMock.mock.calls[0] as [string, RequestInit | undefined];
    expect((firstCall[1] as RequestInit).signal).toBeUndefined();
  });

  it('times a write by default, so a hung submission cannot freeze the button', async () => {
    fetchMock
      .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(new Response(JSON.stringify(PRINCIPAL), { status: 200 }));

    await signIn({ loginName: 'ops', password: 'secret' });

    const post = fetchMock.mock.calls[1] as [string, RequestInit | undefined];
    expect((post[1] as RequestInit).signal).toBeInstanceOf(AbortSignal);
  });

  it('does not time out command dispatch, which is synchronous for up to ten minutes', async () => {
    fetchMock
      .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(answered(200, { exit: 0, stdout: '', stderr: '', timedOut: false }));

    await dispatchCommand('agent-1', { argv: ['echo'], timeoutMillis: 600_000 });

    const post = fetchMock.mock.calls[1] as [string, RequestInit | undefined];
    expect((post[1] as RequestInit).signal).toBeUndefined();
  });

  it('does not time out a script run, whose own deadline can reach ten minutes', async () => {
    fetchMock
      .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(answered(200, { runId: 'r-1', status: 'COMPLETED' }));

    await runScript('script-1', { agentId: 'agent-1', timeoutMillis: 600_000 });

    const post = fetchMock.mock.calls[1] as [string, RequestInit | undefined];
    expect((post[1] as RequestInit).signal).toBeUndefined();
  });

  it('does not time out an upload, whose body is allowed to take its time', async () => {
    fetchMock
      .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(answered(200, { path: '/a.txt', size: 1 }));

    await uploadAssetFile('asset-1', '/a.txt', new File(['x'], 'a.txt'), false);

    const post = fetchMock.mock.calls[1] as [string, RequestInit | undefined];
    expect((post[1] as RequestInit).signal).toBeUndefined();
  });
});

describe('an answered refusal without a machine code', () => {
  it('falls back to the status: 401 is a credential problem', async () => {
    // A body with no error sentence: Boot's own document and empty bodies are the answers this
    // fallback exists for. One that carries text takes the contract's-sentence path instead.
    fetchMock.mockResolvedValueOnce(answered(401, {}));

    const answer = await readSession();

    expect(isFailure(answer)).toBe(true);
    if (!isFailure(answer)) {
      return;
    }
    expect(answer.kind).toBe('credentials');
    expect(answer.code).toBeNull();
    expect(answer.message).toEqual({ key: 'failure.credentials' });
    expect(answer.detail).toBeUndefined();
  });

  it('falls back to the status: an unlabelled 503 is a service outage', async () => {
    fetchMock.mockResolvedValueOnce(answered(503, {}));

    const answer = await readSession();

    expect(isFailure(answer)).toBe(true);
    if (!isFailure(answer)) {
      return;
    }
    expect(answer.kind).toBe('unknown');
    expect(answer.message).toEqual({ key: 'failure.unavailable' });
  });

  it('names a system certificate refusal instead of borrowing the machine sentence', async () => {
    fetchMock.mockResolvedValueOnce(
      answered(503, {
        error: 'lightningpom.system.certificate-key is not configured',
        code: 'SYSTEM_CERTIFICATE_UNAVAILABLE',
      }),
    );

    const answer = await readSession();

    expect(isFailure(answer)).toBe(true);
    if (!isFailure(answer)) {
      return;
    }
    expect(answer.kind).toBe('unknown');
    expect(answer.code).toBe('SYSTEM_CERTIFICATE_UNAVAILABLE');
    expect(answer.message).toEqual({
      text: 'lightningpom.system.certificate-key is not configured',
    });
    expect(answer.detail).toEqual({ key: 'failure.code.systemCertificateUnavailable' });
  });

  it('names a status the catalog has no dedicated sentence for', async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 404 }));

    const answer = await readSession();

    expect(isFailure(answer)).toBe(true);
    if (!isFailure(answer)) {
      return;
    }
    expect(answer.kind).toBe('unknown');
    if (!('key' in answer.message)) {
      expect.fail('a status fallback is our sentence, keyed, not blank');
    }
    expect(answer.message.key).toBe('failure.status');
    expect(answer.message.params).toEqual({ status: 404 });
  });
});

describe('an answered refusal carrying a machine code', () => {
  it('lets the code outrank the status: a 403 that owes a password change is forbidden, not credentials', async () => {
    fetchMock.mockResolvedValueOnce(
      answered(403, { error: 'rotate first', code: 'PASSWORD_CHANGE_REQUIRED' }),
    );

    const answer = await readSession();

    expect(isFailure(answer)).toBe(true);
    if (!isFailure(answer)) {
      return;
    }
    expect(answer.kind).toBe('forbidden');
    expect(answer.code).toBe('PASSWORD_CHANGE_REQUIRED');
    // The contract's sentence shows; ours sits underneath it, keyed so a language switch follows.
    expect(answer.message).toEqual({ text: 'rotate first' });
    expect(answer.detail).toEqual({ key: 'failure.code.passwordChange' });
  });
});

describe('the 404 shape on the wire', () => {
  it('gives an unknown API path its own sentence instead of the status fallback', async () => {
    fetchMock.mockResolvedValueOnce(
      answered(404, { error: 'no such API route', code: 'UNKNOWN_PATH' }),
    );

    const answer = await readSession();

    expect(isFailure(answer)).toBe(true);
    if (!isFailure(answer)) {
      return;
    }
    expect(answer.code).toBe('UNKNOWN_PATH');
    expect(answer.detail).toEqual({ key: 'failure.code.unknownPath' });
  });
});

describe('signing in', () => {
  it('retries once through a fresh CSRF key when the first submission is refused for CSRF', async () => {
    fetchMock
      .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(answered(403, { error: 'token does not pair', code: 'CSRF_REQUIRED' }))
      .mockResolvedValueOnce(answered(200, { token: 't2', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(new Response(JSON.stringify(PRINCIPAL), { status: 200 }));

    const result = await signIn({ loginName: 'ops', password: 'secret', tenant: 'tenant-a' });

    expect(isFailure(result)).toBe(false);
    if (isFailure(result)) {
      return;
    }
    if ('mfaRequired' in result) {
      expect.fail('this fixture answered with a session, not a challenge');
      return;
    }
    expect(result.id).toBe('op-1');
    expect(fetchMock).toHaveBeenCalledTimes(4);
    const attempts = fetchMock.mock.calls as [string, RequestInit][];
    const firstPost = attempts[1]?.[1];
    const retriedPost = attempts[3]?.[1];
    if (firstPost === undefined || retriedPost === undefined) {
      expect.fail('both submissions must have been made to the login route');
    }
    expect(firstPost.body).toContain('ops');
    expect(firstPost.body).toContain('"tenant":"tenant-a"');
    expect(retriedPost.body).toContain('"tenant":"tenant-a"');
    expect((retriedPost.headers as Record<string, string>)['X-CSRF']).toBe('t2');
  });

  it('does not retry when the refusal is not about CSRF', async () => {
    fetchMock
      .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(answered(401, { error: 'no such operator', code: 'CREDENTIALS' }));

    const result = await signIn({ loginName: 'ops', password: 'wrong' });

    expect(isFailure(result)).toBe(true);
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });
});

describe('the sign-in challenge and its second half', () => {
  it('returns the challenge when the password is right and a code is owed', async () => {
    fetchMock
      .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(answered(401, { error: 'code required', code: 'MFA_REQUIRED' }));

    const result = await signIn({ loginName: 'ops', password: 'secret' });

    expect(isFailure(result)).toBe(false);
    if (!isFailure(result) && 'mfaRequired' in result) {
      expect(result.mfaRequired).toBe(true);
    } else {
      expect.fail('a second factor owed is a challenge, not a failure and not a session');
    }
  });

  it('sends the code with the second submission and returns the guarded session', async () => {
    fetchMock
      .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(new Response(JSON.stringify(PRINCIPAL), { status: 200 }));

    const result = await signIn(
      { loginName: 'ops', password: 'secret', tenant: 'tenant-a' },
      '123456',
    );

    expect(isFailure(result)).toBe(false);
    const attempts = fetchMock.mock.calls as [string, RequestInit][];
    expect(attempts[1]?.[1].body).toContain('123456');
    expect(attempts[1]?.[1].body).toContain('"tenant":"tenant-a"');
  });

  it('omits a blank tenant so the server keeps its STANDALONE default', async () => {
    fetchMock
      .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(new Response(JSON.stringify(PRINCIPAL), { status: 200 }));

    await signIn({ loginName: 'ops', password: 'secret', tenant: '   ' });

    const attempts = fetchMock.mock.calls as [string, RequestInit][];
    expect(attempts[1]?.[1].body).not.toContain('tenant');
  });

  it('treats MFA_REQUIRED after the CSRF retry as the challenge too', async () => {
    fetchMock
      .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(answered(403, { error: 'token does not pair', code: 'CSRF_REQUIRED' }))
      .mockResolvedValueOnce(answered(200, { token: 't2', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(answered(401, { error: 'code required', code: 'MFA_REQUIRED' }));

    const result = await signIn({ loginName: 'ops', password: 'secret' });

    expect(isFailure(result)).toBe(false);
    if (isFailure(result) || !('mfaRequired' in result)) {
      expect.fail('the retried submission still owes a code');
    }
  });

  it('clears the pending marker on 204 and names the throttle on 429', async () => {
    fetchMock
      .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(new Response(null, { status: 204 }))
      .mockResolvedValueOnce(answered(200, { token: 't2', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(answered(429, { error: 'too many', code: 'MFA_THROTTLED' }));

    expect(await verifyMfaCode('123456')).toBeNull();
    const refused = await verifyMfaCode('000000');
    expect(refused?.kind).toBe('throttled');
    expect(refused?.code).toBe('MFA_THROTTLED');
  });
});

describe('accepting an invitation', () => {
  it('returns the session the invitation opened, through the generated guard', async () => {
    fetchMock
      .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(new Response(JSON.stringify(PRINCIPAL), { status: 200 }));

    const result = await acceptInvitation('invite-code', 'a-long-password');

    expect(isFailure(result)).toBe(false);
    if (!isFailure(result)) {
      expect(result.id).toBe('op-1');
    }
  });

  it("keeps the invitation's refusal as the shared failure shape", async () => {
    fetchMock
      .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(answered(400, { error: 'expired', code: 'INVITATION_INVALID' }));

    const result = await acceptInvitation('spent-code', 'a-long-password');

    expect(isFailure(result)).toBe(true);
    if (isFailure(result)) {
      expect(result.code).toBe('INVITATION_INVALID');
    }
  });
});

describe('evicting a session', () => {
  it('treats 204 as the whole answer', async () => {
    fetchMock
      .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(new Response(null, { status: 204 }));

    expect(await evictSession('s-1')).toBe(true);
  });

  it('reports a refused eviction as a credentials failure', async () => {
    fetchMock
      .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(answered(401, { error: 'signed out', code: 'NOT_SIGNED_IN' }));

    const refused = await evictSession('s-1');

    expect(refused).not.toBe(true);
    if (refused !== true) {
      expect(refused.kind).toBe('credentials');
    }
  });
});

describe('signing out', () => {
  it("treats the contract's 204 answer as done", async () => {
    fetchMock
      .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(new Response(null, { status: 204 }));

    expect(await signOut()).toBeNull();
  });

  it('keeps the operator signed in when the server refuses', async () => {
    fetchMock
      .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
      .mockResolvedValueOnce(answered(500, {}));

    const refusal = await signOut();

    expect(refusal).not.toBeNull();
    expect(refusal?.kind).toBe('unknown');
  });
});

describe('a successful answer whose body is not JSON', () => {
  it('turns the CSRF read into a Failure instead of a SyntaxError', async () => {
    // A proxy's HTML error page or an SPA fallback answers 200; every write starts at this read, so a
    // parse failure here must reach the caller as a sentence, not as an unhandled rejection.
    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          new Response('<html>proxy error page</html>', {
            status: 200,
            headers: { 'Content-Type': 'text/html' },
          }),
      ),
    );

    const answer = await takeCsrfKey();

    expect(isFailure(answer)).toBe(true);
    if (isFailure(answer)) {
      expect(answer.kind).toBe('unreachable');
    }
  });
});

describe('the isFailure guard at its boundary', () => {
  it('does not mistake a non-object JSON body for a Failure', () => {
    // A 200 with `null`, a number or a string body must pass through as an answer, not be flagged as a
    // refusal; the guard only recognises the failure envelope.
    expect(isFailure(null)).toBe(false);
    expect(isFailure(42)).toBe(false);
    expect(isFailure('kind')).toBe(false);
    expect(isFailure({ kind: 'unknown' })).toBe(true);
  });
});
