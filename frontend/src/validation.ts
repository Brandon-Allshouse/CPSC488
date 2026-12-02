// Mirrors the rules in AuthController.java / PasswordPolicy.java so users get instant feedback.
// The backend re-checks everything (plus the breached-password check); this is for
// convenience, not security.

// The longest email address accepted, same as the backend (the practical limit from RFC 5321).
export const MAX_EMAIL = 254;
// NIST SP 800-63B rev. 4: at least 15 characters when the password is the only factor,
// and allow at least 64. No composition rules.
export const MIN_PASSWORD = 15;
// The longest password accepted, same as PasswordPolicy.java. Plenty for a passphrase.
export const MAX_PASSWORD = 128;
// Username length, same as the USERNAME pattern in AuthController.java.
export const MIN_USERNAME = 3;
export const MAX_USERNAME = 30;

// Two-step codes, same as Mfa.java and RecoveryCodes.java: an app code is 6 digits, a recovery
// code 24 letters a-z and digits 2-7 (shown in groups of four with dashes), and the backend
// refuses anything longer than 64 characters before even looking at it.
export const APP_CODE_DIGITS = 6;
export const RECOVERY_CODE_LENGTH = 24;
export const MAX_CODE_INPUT = 64;
// Apps show codes as "123 456", so the box leaves room for the space.
export const APP_CODE_INPUT = APP_CODE_DIGITS + 1;

// Same as PlaylistController.MAX_NAME.
export const MAX_PLAYLIST_NAME = 50;
// Same as AdminController.MAX_REASON and MAX_SEARCH.
export const MAX_ADMIN_REASON = 200;
export const MAX_ADMIN_SEARCH = 100;

const EMAIL = /^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/;
const USERNAME = new RegExp(`^[A-Za-z0-9_]{${MIN_USERNAME},${MAX_USERNAME}}$`);
const APP_CODE = new RegExp(`^[0-9]{${APP_CODE_DIGITS}}$`);
const RECOVERY_CODE = new RegExp(`^[a-z2-7]{${RECOVERY_CODE_LENGTH}}$`);

/** Length in Unicode characters (code points) after NFKC normalization, matching the backend. */
export function passwordLength(password: string): number {
  return [...password.normalize('NFKC')].length;
}

/** The error to show for an email, or null if it looks fine. */
export function validateEmail(email: string): string | null {
  const trimmed = email.trim();
  if (!trimmed) return 'Email is required.';
  if (trimmed.length > MAX_EMAIL || !EMAIL.test(trimmed)) return 'Please enter a valid email address.';
  return null;
}

/** The error to show for a username, or null if it's 3-30 letters, numbers or underscores. */
export function validateUsername(username: string): string | null {
  if (!USERNAME.test(username.trim())) {
    return `Username must be ${MIN_USERNAME}-${MAX_USERNAME} characters: letters, numbers, or underscores.`;
  }
  return null;
}

/** The error to show for a new password (sign up only), or null if its length is allowed. */
export function validateNewPassword(password: string): string | null {
  const length = passwordLength(password);
  if (length < MIN_PASSWORD) {
    return `Password must be at least ${MIN_PASSWORD} characters. A few random words works well.`;
  }
  if (length > MAX_PASSWORD) return `Password must be at most ${MAX_PASSWORD} characters.`;
  return null;
}

/** The error for a code from the authenticator app, or null if it's 6 digits (spaces allowed). */
export function validateAppCode(code: string): string | null {
  // Letters, a decimal point, a minus sign or a 7th digit can never be a code, so they're caught
  // here instead of costing one of the few guesses the backend allows.
  return APP_CODE.test(code.replace(/\s/g, '')) ? null : `Enter the ${APP_CODE_DIGITS}-digit code from your app.`;
}

/** The error for a recovery code, or null if it has the right shape. Dashes, spaces and case don't matter. */
export function validateRecoveryCode(code: string): string | null {
  if (code.trim() === '') return 'Enter one of your recovery codes.';
  if (code.length > MAX_CODE_INPUT || !RECOVERY_CODE.test(code.replace(/[\s-]/g, '').toLowerCase())) {
    return "That isn't a recovery code. They look like abcd-efgh-ijkl-mnop-qrst-uvwx.";
  }
  return null;
}

/**
 * The error for a box that takes either kind of code, or null. Only digits means an app code;
 * anything with letters is checked as a recovery code.
 */
export function validateTwoStepCode(code: string): string | null {
  if (code.trim() === '') return 'Enter the code from your authenticator app, or a recovery code.';
  if (/^[\d\s]+$/.test(code)) return validateAppCode(code);
  return validateRecoveryCode(code) === null
    ? null
    : `Enter the ${APP_CODE_DIGITS}-digit code from your app, or a recovery code like abcd-efgh-ijkl-mnop-qrst-uvwx.`;
}

const YOUTUBE_ID = /^[A-Za-z0-9_-]{11}$/;
const YOUTUBE_HOSTS = ['youtube.com', 'www.youtube.com', 'm.youtube.com', 'youtu.be', 'www.youtube-nocookie.com'];

/**
 * Gets the video id from what an admin pasted: a bare id, or a YouTube link (watch, youtu.be,
 * shorts or embed). Returns null if it isn't one. The backend checks the id again.
 */
export function parseYoutubeId(input: string): string | null {
  const trimmed = input.trim();
  if (YOUTUBE_ID.test(trimmed)) return trimmed;

  let url: URL;
  try {
    url = new URL(trimmed.includes('://') ? trimmed : `https://${trimmed}`);
  } catch {
    return null;
  }
  // Only real web links. javascript:// and other schemes can still have a youtube.com "host".
  if (url.protocol !== 'https:' && url.protocol !== 'http:') return null;
  if (!YOUTUBE_HOSTS.includes(url.hostname.toLowerCase())) return null;

  const fromQuery = url.searchParams.get('v');
  const parts = url.pathname.split('/').filter(Boolean);
  const fromPath = url.hostname.endsWith('youtu.be') ? parts[0] : ['shorts', 'embed', 'live'].includes(parts[0]) ? parts[1] : undefined;
  const id = fromQuery ?? fromPath;
  return id && YOUTUBE_ID.test(id) ? id : null;
}
