// Two-step verification on the Account page (/api/me/mfa). The login code step is in auth.ts.

import { request } from './client';

/** Whether two-step verification is on, and how many one-time recovery codes are unused. */
export interface MfaStatus {
  enabled: boolean;
  recoveryCodesLeft: number;
}

/** What setup shows: the secret for typing in, its otpauth:// link and the QR code's grid. */
export interface MfaSetup {
  secret: string;
  uri: string;
  // One string per row, '1' for a dark square. Drawn by QrCode.tsx.
  qr: { size: number; rows: string[] };
}

const ROW = /^[01]+$/;

/** Whether two-step verification is on, and how many recovery codes are left. */
export async function fetchMfaStatus(): Promise<MfaStatus> {
  return request<MfaStatus>('/api/me/mfa');
}

/** Starts setup (needs the current password). Nothing changes for login until enableMfa succeeds. */
export async function startMfaSetup(password: string): Promise<MfaSetup> {
  const setup = await request<MfaSetup>('/api/me/mfa/setup', {
    method: 'POST',
    body: JSON.stringify({ password }),
  });
  // The grid becomes SVG squares, so refuse anything that isn't a square of 0s and 1s.
  const { size, rows } = setup.qr;
  if (!Array.isArray(rows) || rows.length !== size || !rows.every((r) => typeof r === 'string' && r.length === size && ROW.test(r))) {
    throw new Error("Couldn't show the QR code. Try again.");
  }
  return setup;
}

/** Turns two-step verification on with the first code from the app. Returns recovery codes, shown once. */
export async function enableMfa(code: string): Promise<string[]> {
  const { recoveryCodes } = await request<{ recoveryCodes: string[] }>('/api/me/mfa/enable', {
    method: 'POST',
    body: JSON.stringify({ code }),
  });
  return recoveryCodes;
}

/** New recovery codes; the old ones stop working. Needs the password and a current code. */
export async function regenerateRecoveryCodes(password: string, code: string): Promise<string[]> {
  const { recoveryCodes } = await request<{ recoveryCodes: string[] }>('/api/me/mfa/recovery-codes', {
    method: 'POST',
    body: JSON.stringify({ password, code }),
  });
  return recoveryCodes;
}

/** Turns two-step verification off. Needs the password and a current code (or a recovery code). */
export async function disableMfa(password: string, code: string): Promise<void> {
  await request<void>('/api/me/mfa', {
    method: 'DELETE',
    body: JSON.stringify({ password, code }),
  });
}
