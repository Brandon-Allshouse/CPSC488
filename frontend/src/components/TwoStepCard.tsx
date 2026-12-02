import { useEffect, useState, type FormEvent, type ReactNode } from 'react';
import { CheckCircle2, CircleAlert, Copy, KeyRound, Loader2, ShieldCheck, ShieldOff } from 'lucide-react';
import { isSessionExpired } from '../api/client';
import {
  disableMfa,
  enableMfa,
  fetchMfaStatus,
  regenerateRecoveryCodes,
  startMfaSetup,
  type MfaSetup,
  type MfaStatus,
} from '../api/mfa';
import QrCode from '@/components/QrCode';
import { Alert } from '@/components/ui/alert';
import { Button } from '@/components/ui/button';
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card';
import { Input } from '@/components/ui/input';
import { Label } from '@/components/ui/label';
import { useStableCallback } from '@/lib/useStableCallback';
import { APP_CODE_INPUT, MAX_CODE_INPUT, validateAppCode, validateTwoStepCode } from '../validation';

// How many recovery codes a fresh set has (RecoveryCodes.COUNT), and when to suggest new ones.
const RECOVERY_CODE_COUNT = 10;
const LOW_RECOVERY_CODES = 3;

interface Props {
  /** The session ended some other way (401): show the login page. */
  onLogout: () => void;
  /** Told whether two-step is on once it's loaded and after each change, so other cards can ask for a code. */
  onEnabledChange?: (enabled: boolean) => void;
}

// idle: the status and buttons. password/scan: the two setup steps. codes: new recovery codes,
// shown once. disable/regenerate: the forms that need the password and a code.
type View = 'idle' | 'password' | 'scan' | 'codes' | 'disable' | 'regenerate';

/** The secret in groups of four, which is easier to type into an app by hand. */
export function groupSecret(secret: string): string {
  return secret.replace(/(.{4})(?=.)/g, '$1 ');
}

/**
 * Account page card: two-step verification with an authenticator app. Setting it up needs the
 * password, then a code from the app to prove it works; turning it off or getting new recovery
 * codes needs the password and a code. The backend checks all of it again.
 */
export default function TwoStepCard({ onLogout, onEnabledChange }: Props) {
  const [status, setStatus] = useState<MfaStatus | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [view, setView] = useState<View>('idle');
  const [password, setPassword] = useState('');
  const [code, setCode] = useState('');
  const [setup, setSetup] = useState<MfaSetup | null>(null);
  const [recoveryCodes, setRecoveryCodes] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState<string | null>(null);
  const [copied, setCopied] = useState(false);
  const loggedOut = useStableCallback(onLogout);
  // Bumped by "Try again" after a failed load, which runs the load below again.
  const [loadTries, setLoadTries] = useState(0);

  // Loads whether two-step verification is on. `cancelled` drops the answer if the card is gone.
  useEffect(() => {
    let cancelled = false;
    setLoadError(null);
    fetchMfaStatus()
      .then((s) => {
        if (!cancelled) setStatus(s);
      })
      .catch((err) => {
        if (cancelled) return;
        if (isSessionExpired(err)) {
          loggedOut();
          return;
        }
        setLoadError(err instanceof Error ? err.message : "Couldn't load your two-step verification settings.");
      });
    return () => {
      cancelled = true;
    };
  }, [loggedOut, loadTries]);

  // Every status change (the load, turning on, turning off) goes through setStatus, so watching
  // `enabled` here catches all of them without each handler having to remember.
  const enabled = status?.enabled;
  const enabledChanged = useStableCallback((on: boolean) => onEnabledChange?.(on));
  useEffect(() => {
    if (enabled !== undefined) enabledChanged(enabled);
  }, [enabled, enabledChanged]);

  // Switches view and clears every field and message, so a password or code never carries over.
  function show(next: View) {
    setView(next);
    setPassword('');
    setCode('');
    setError(null);
    setDone(null);
    setCopied(false);
    if (next !== 'scan') setSetup(null);
    if (next !== 'codes') setRecoveryCodes([]);
  }

  // Runs one request at a time. 401 means the session is gone; everything else shows its message.
  async function run(work: () => Promise<void>, fallback: string) {
    if (busy) return;
    setBusy(true);
    setError(null);
    try {
      await work();
    } catch (err) {
      if (isSessionExpired(err)) {
        loggedOut();
        return;
      }
      setError(err instanceof Error ? err.message : fallback);
    } finally {
      setBusy(false);
    }
  }

  // Setup step 1: check the password and get the secret and QR code.
  function handleStart(event: FormEvent) {
    event.preventDefault();
    if (password === '') {
      setError('Enter your current password.');
      return;
    }
    void run(async () => {
      const started = await startMfaSetup(password);
      setPassword('');
      setSetup(started);
      setView('scan');
    }, "Couldn't start setup. Try again.");
  }

  // Setup step 2: the first code from the app turns it on and returns the recovery codes.
  function handleEnable(event: FormEvent) {
    event.preventDefault();
    const problem = validateAppCode(code);
    if (problem) {
      setError(problem);
      return;
    }
    void run(async () => {
      const codes = await enableMfa(code);
      setStatus({ enabled: true, recoveryCodesLeft: codes.length });
      setSetup(null);
      setCode('');
      setRecoveryCodes(codes);
      setView('codes');
      // The backend ends every other session when two-step goes on, so say so.
      setDone('Two-step verification is on. Your other devices were signed out.');
    }, "Couldn't turn on two-step verification. Try again.");
  }

  // The shared form for turning it off and for new recovery codes; `view` says which one.
  function handlePasswordAndCode(event: FormEvent) {
    event.preventDefault();
    if (password === '' || code.trim() === '') {
      setError('Enter your password and a code.');
      return;
    }
    const problem = validateTwoStepCode(code);
    if (problem) {
      setError(problem);
      return;
    }
    if (view === 'disable') {
      void run(async () => {
        await disableMfa(password, code);
        show('idle');
        setStatus({ enabled: false, recoveryCodesLeft: 0 });
        setDone('Two-step verification is off.');
      }, "Couldn't turn off two-step verification. Try again.");
    } else {
      void run(async () => {
        const codes = await regenerateRecoveryCodes(password, code);
        setPassword('');
        setCode('');
        setStatus({ enabled: true, recoveryCodesLeft: codes.length });
        setRecoveryCodes(codes);
        setView('codes');
      }, "Couldn't make new recovery codes. Try again.");
    }
  }

  // Copies the recovery codes. The clipboard can be blocked, so failing says to copy by hand.
  async function copyCodes() {
    try {
      await navigator.clipboard.writeText(recoveryCodes.join('\n'));
      setCopied(true);
    } catch {
      setError("Couldn't copy. Select the codes and copy them yourself.");
    }
  }

  const errorAlert = error && (
    <Alert variant="destructive" role="alert">
      <CircleAlert aria-hidden="true" />
      {error}
    </Alert>
  );
  const spinner = <Loader2 aria-hidden="true" className="animate-spin" />;

  let body: ReactNode;
  if (loadError) {
    body = (
      <Alert variant="destructive" role="alert">
        <CircleAlert aria-hidden="true" />
        <span>{loadError}</span>
        <Button type="button" variant="outline" size="sm" onClick={() => setLoadTries((n) => n + 1)}>
          Try again
        </Button>
      </Alert>
    );
  } else if (!status) {
    body = <p className="text-sm text-muted-foreground">Loading…</p>;
  } else if (view === 'password') {
    body = (
      <form className="flex max-w-md flex-col gap-4" onSubmit={handleStart} noValidate>
        <div className="flex flex-col gap-2">
          <Label htmlFor="mfa-setup-password">Current password</Label>
          <Input id="mfa-setup-password" type="password" autoComplete="current-password" value={password}
            onChange={(e) => setPassword(e.target.value)} required />
        </div>
        {errorAlert}
        <div className="flex gap-2">
          <Button type="submit" disabled={busy}>{busy ? spinner : null}Continue</Button>
          <Button type="button" variant="ghost" onClick={() => show('idle')}>Cancel</Button>
        </div>
      </form>
    );
  } else if (view === 'scan' && setup) {
    body = (
      <form className="flex max-w-md flex-col gap-4" onSubmit={handleEnable} noValidate>
        <p className="text-sm">
          Scan this with an authenticator app, like Google Authenticator or Microsoft Authenticator.
        </p>
        <QrCode rows={setup.qr.rows} label="QR code for your authenticator app" />
        <div className="text-sm">
          <p className="text-muted-foreground">Can&apos;t scan it? Enter this key in the app instead:</p>
          <code className="mt-1 block font-mono text-base tracking-wider break-all" data-testid="mfa-secret">
            {groupSecret(setup.secret)}
          </code>
        </div>
        <div className="flex flex-col gap-2">
          <Label htmlFor="mfa-setup-code">6-digit code from the app</Label>
          <Input id="mfa-setup-code" type="text" inputMode="numeric" autoComplete="one-time-code" maxLength={APP_CODE_INPUT}
            value={code} onChange={(e) => setCode(e.target.value)} required />
        </div>
        {errorAlert}
        <div className="flex gap-2">
          <Button type="submit" disabled={busy}>{busy ? spinner : <ShieldCheck aria-hidden="true" />}Turn on</Button>
          <Button type="button" variant="ghost" onClick={() => show('idle')}>Cancel</Button>
        </div>
      </form>
    );
  } else if (view === 'codes') {
    body = (
      <div className="flex max-w-md flex-col gap-4">
        <Alert variant="success" role="status">
          <CheckCircle2 aria-hidden="true" />
          {done && `${done} `}Save these recovery codes somewhere safe. Each one works once if you lose your phone. You won&apos;t see them again.
        </Alert>
        <ul className="grid gap-1 font-mono text-sm sm:grid-cols-2" aria-label="Recovery codes">
          {recoveryCodes.map((c) => (
            <li key={c}>{c}</li>
          ))}
        </ul>
        {errorAlert}
        <div className="flex gap-2">
          <Button type="button" variant="outline" onClick={() => void copyCodes()}>
            <Copy aria-hidden="true" />
            {copied ? 'Copied' : 'Copy codes'}
          </Button>
          <Button type="button" onClick={() => show('idle')}>I saved them</Button>
        </div>
      </div>
    );
  } else if (view === 'disable' || view === 'regenerate') {
    body = (
      <form className="flex max-w-md flex-col gap-4" onSubmit={handlePasswordAndCode} noValidate>
        <div className="flex flex-col gap-2">
          <Label htmlFor="mfa-password">Current password</Label>
          <Input id="mfa-password" type="password" autoComplete="current-password" value={password}
            onChange={(e) => setPassword(e.target.value)} required />
        </div>
        <div className="flex flex-col gap-2">
          <Label htmlFor="mfa-code">Code from your app, or a recovery code</Label>
          <Input id="mfa-code" type="text" autoComplete="one-time-code" autoCapitalize="none" spellCheck={false}
            maxLength={MAX_CODE_INPUT} value={code} onChange={(e) => setCode(e.target.value)} required />
        </div>
        {errorAlert}
        <div className="flex gap-2">
          <Button type="submit" variant={view === 'disable' ? 'destructive' : 'default'} disabled={busy}>
            {busy ? spinner : view === 'disable' ? <ShieldOff aria-hidden="true" /> : <KeyRound aria-hidden="true" />}
            {view === 'disable' ? 'Turn off' : 'Get new codes'}
          </Button>
          <Button type="button" variant="ghost" onClick={() => show('idle')}>Cancel</Button>
        </div>
      </form>
    );
  } else if (status.enabled) {
    body = (
      <div className="flex flex-col gap-4">
        <p className="flex items-center gap-2 text-sm font-medium">
          <ShieldCheck aria-hidden="true" className="size-4 text-emerald-600" />
          On. {status.recoveryCodesLeft} of {RECOVERY_CODE_COUNT} recovery codes left.
        </p>
        {status.recoveryCodesLeft <= LOW_RECOVERY_CODES && (
          <p className="text-sm text-muted-foreground">You&apos;re running low on recovery codes. Get new ones.</p>
        )}
        {done && (
          <Alert variant="success" role="status">
            <CheckCircle2 aria-hidden="true" />
            {done}
          </Alert>
        )}
        <div className="flex flex-wrap gap-2">
          <Button type="button" variant="outline" onClick={() => show('regenerate')}>
            <KeyRound aria-hidden="true" />
            New recovery codes
          </Button>
          <Button type="button" variant="outline" onClick={() => show('disable')}>
            <ShieldOff aria-hidden="true" />
            Turn off
          </Button>
        </div>
      </div>
    );
  } else {
    body = (
      <div className="flex flex-col gap-4">
        <p className="text-sm text-muted-foreground">Off. You log in with just your password.</p>
        {done && (
          <Alert variant="success" role="status">
            <CheckCircle2 aria-hidden="true" />
            {done}
          </Alert>
        )}
        <div>
          <Button type="button" onClick={() => show('password')}>
            <ShieldCheck aria-hidden="true" />
            Set up
          </Button>
        </div>
      </div>
    );
  }

  return (
    <Card>
      <CardHeader>
        <CardTitle id="two-step-title">Two-step verification</CardTitle>
        <CardDescription>
          After your password, also enter a code from an app on your phone. Someone who learns your password
          still can&apos;t get in.
        </CardDescription>
      </CardHeader>
      <CardContent>{body}</CardContent>
    </Card>
  );
}
