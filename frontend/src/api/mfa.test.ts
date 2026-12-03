import { afterEach, describe, expect, it, vi } from 'vitest';
import { disableMfa, enableMfa, fetchMfaStatus, regenerateRecoveryCodes, startMfaSetup } from './mfa';

const PASSWORD = 'quiet lemon river walk';
const setup = {
  secret: 'GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ',
  uri: 'otpauth://totp/BrainFeed:test%40sru.edu?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=BrainFeed',
  qr: { size: 3, rows: ['101', '010', '111'] },
};

// Swaps in a fake fetch that answers every request with this body, and returns it so the test
// can check what was sent. A 204 gets an empty body, like the real backend.
function fakeFetch(body: unknown, status = 200) {
  const fetchMock = vi.fn().mockResolvedValue(
    status === 204 ? new Response(null, { status }) : new Response(JSON.stringify(body), { status }),
  );
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('mfa api', () => {
  it('fetchMfaStatus reads the status', async () => {
    const fetchMock = fakeFetch({ enabled: true, recoveryCodesLeft: 7 });
    expect(await fetchMfaStatus()).toEqual({ enabled: true, recoveryCodesLeft: 7 });
    expect(fetchMock.mock.calls[0][0]).toBe('/api/me/mfa');
  });

  it('startMfaSetup sends the password and returns the secret and QR grid', async () => {
    const fetchMock = fakeFetch(setup);
    expect(await startMfaSetup(PASSWORD)).toEqual(setup);
    const [path, init] = fetchMock.mock.calls[0];
    expect(path).toBe('/api/me/mfa/setup');
    expect(init.method).toBe('POST');
    expect(init.headers['Content-Type']).toBe('application/json');
    expect(JSON.parse(init.body)).toEqual({ password: PASSWORD });
  });

  it('startMfaSetup refuses a QR grid that is not a square of 0s and 1s', async () => {
    for (const qr of [
      { size: 3, rows: ['101', '010'] },
      { size: 3, rows: ['101', '010', '11'] },
      { size: 3, rows: ['101', '0<0', '111'] },
      { size: 1, rows: [1] },
    ]) {
      fakeFetch({ ...setup, qr });
      await expect(startMfaSetup(PASSWORD)).rejects.toThrow("Couldn't show the QR code.");
    }
  });

  it('enableMfa sends the code and returns the recovery codes', async () => {
    const codes = ['abcd-efgh-ijkl-mnop-qrst-uvwx'];
    const fetchMock = fakeFetch({ recoveryCodes: codes });
    expect(await enableMfa('123456')).toEqual(codes);
    const [path, init] = fetchMock.mock.calls[0];
    expect(path).toBe('/api/me/mfa/enable');
    expect(JSON.parse(init.body)).toEqual({ code: '123456' });
  });

  it('regenerateRecoveryCodes sends the password and code', async () => {
    const fetchMock = fakeFetch({ recoveryCodes: ['a'] });
    expect(await regenerateRecoveryCodes(PASSWORD, '123456')).toEqual(['a']);
    const [path, init] = fetchMock.mock.calls[0];
    expect(path).toBe('/api/me/mfa/recovery-codes');
    expect(init.method).toBe('POST');
    expect(JSON.parse(init.body)).toEqual({ password: PASSWORD, code: '123456' });
  });

  it('disableMfa sends the password and code in a JSON DELETE', async () => {
    const fetchMock = fakeFetch(null, 204);
    await disableMfa(PASSWORD, '123456');
    const [path, init] = fetchMock.mock.calls[0];
    expect(path).toBe('/api/me/mfa');
    expect(init.method).toBe('DELETE');
    expect(init.headers['Content-Type']).toBe('application/json');
    expect(JSON.parse(init.body)).toEqual({ password: PASSWORD, code: '123456' });
  });

  it('passes on the backend message for a wrong code', async () => {
    fakeFetch({ error: "That code isn't right." }, 403);
    await expect(disableMfa(PASSWORD, '000000')).rejects.toThrow("That code isn't right.");
  });
});
