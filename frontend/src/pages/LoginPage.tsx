import { useState, type FormEvent } from 'react';
import { login, register, verifyLoginCode, type User } from '../api/auth';
import { CircleAlert } from 'lucide-react';
import AuthLayout from '@/components/layout/AuthLayout';
import ProductPitch from '@/components/ProductPitch';
import { Alert } from '@/components/ui/alert';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Label } from '@/components/ui/label';
import {
  APP_CODE_INPUT,
  MAX_CODE_INPUT,
  MAX_EMAIL,
  MAX_USERNAME,
  MIN_PASSWORD,
  MIN_USERNAME,
  passwordLength,
  validateAppCode,
  validateEmail,
  validateNewPassword,
  validateRecoveryCode,
  validateUsername,
} from '../validation';

// One page with two modes: logging in and signing up. They share the email and password fields.
type Mode = 'login' | 'register';

interface Props {
  onAuthenticated: (user: User) => void;
  onGuest: () => void;
}

/** The first screen: log in, sign up, or continue as a guest. Checks the fields before sending them. */
export default function LoginPage({ onAuthenticated, onGuest }: Props) {
  const [mode, setMode] = useState<Mode>('login');
  const [email, setEmail] = useState('');
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [showPassword, setShowPassword] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  // After a right password on an account with two-step verification: the code step.
  const [codeStep, setCodeStep] = useState(false);
  const [code, setCode] = useState('');
  const [useRecoveryCode, setUseRecoveryCode] = useState(false);

  const isRegister = mode === 'register';

  // Clear passwords when switching so they don't linger in state or appear in the other form.
  function switchMode(next: Mode) {
    setMode(next);
    setError(null);
    setPassword('');
    setConfirmPassword('');
    setShowPassword(false);
  }

  // Logs in or signs up. With two-step verification on, a right password leads to the code step.
  async function handleSubmit(e: FormEvent) {
    e.preventDefault();
    setError(null);

    // Quick checks for instant feedback; the backend validates everything again. Login only checks
    // the email format and that a password was typed. It must never apply the new-password rules,
    // or accounts created under older rules would be locked out if the rules change.
    const problem = isRegister
      ? validateEmail(email) ??
        validateUsername(username) ??
        validateNewPassword(password) ??
        (password !== confirmPassword ? 'Passwords do not match.' : null)
      : validateEmail(email) ?? (password ? null : 'Password is required.');
    if (problem) {
      setError(problem);
      return;
    }

    setSubmitting(true);
    try {
      if (isRegister) {
        onAuthenticated(await register(email, username, password));
        return;
      }
      const result = await login(email, password);
      if ('user' in result) {
        onAuthenticated(result.user);
        return;
      }
      // The password was right; the backend now wants a code. The password isn't needed again.
      setPassword('');
      setShowPassword(false);
      setCode('');
      setUseRecoveryCode(false);
      setCodeStep(true);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Something went wrong.');
    } finally {
      setSubmitting(false);
    }
  }

  // The code step: sends an app code (6 digits) or a recovery code. A wrong one clears the box.
  async function handleCode(e: FormEvent) {
    e.preventDefault();
    if (submitting) return;
    const typed = code.replace(/\s/g, '');
    const problem = useRecoveryCode ? validateRecoveryCode(code) : validateAppCode(code);
    if (problem) {
      setError(problem);
      return;
    }
    setError(null);
    setSubmitting(true);
    try {
      onAuthenticated(await verifyLoginCode(typed));
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Something went wrong.');
      setCode('');
    } finally {
      setSubmitting(false);
    }
  }

  // Back to the email and password form. The pending login on the server simply expires.
  function startOver() {
    setCodeStep(false);
    setCode('');
    setError(null);
  }

  if (codeStep) {
    return (
      <AuthLayout
        name="login"
        aside={<ProductPitch />}
        title="Two-step verification"
        description={
          useRecoveryCode
            ? 'Enter one of the recovery codes you saved. Each one works once.'
            : 'Enter the 6-digit code from your authenticator app.'
        }
      >
        <form id="code-form" className="flex flex-col gap-4" onSubmit={handleCode} noValidate>
          <div className="flex flex-col gap-2">
            <Label htmlFor="login-code">{useRecoveryCode ? 'Recovery code' : 'Code'}</Label>
            <Input
              // a fresh input when switching, so the keyboard type and autofill hints update
              key={useRecoveryCode ? 'recovery' : 'app'}
              id="login-code"
              type="text"
              autoComplete="one-time-code"
              inputMode={useRecoveryCode ? 'text' : 'numeric'}
              autoCapitalize="none"
              spellCheck={false}
              maxLength={useRecoveryCode ? MAX_CODE_INPUT : APP_CODE_INPUT}
              placeholder={useRecoveryCode ? 'abcd-efgh-ijkl-mnop-qrst-uvwx' : '123456'}
              value={code}
              onChange={(e) => setCode(e.target.value)}
              required
              autoFocus
            />
          </div>

          {error && (
            <Alert variant="destructive" role="alert">
              <CircleAlert aria-hidden="true" />
              {error}
            </Alert>
          )}

          <Button type="submit" size="lg" disabled={submitting}>
            {submitting ? 'Please wait…' : 'Verify'}
          </Button>
        </form>

        <Button
          variant="link"
          onClick={() => {
            setUseRecoveryCode((r) => !r);
            setCode('');
            setError(null);
          }}
        >
          {useRecoveryCode ? 'Use the code from your app' : 'Lost your phone? Use a recovery code'}
        </Button>
        <Button variant="outline" onClick={startOver}>
          Start over
        </Button>
      </AuthLayout>
    );
  }

  return (
    <AuthLayout
      name="login"
      aside={<ProductPitch />}
      title={isRegister ? 'Create your account' : 'Welcome back'}
      description={
        isRegister
          ? 'Save your interests and get a feed that actually teaches you something.'
          : 'Log in to pick up your feed where you left off.'
      }
    >
      {/* noValidate: we show our own error messages instead of the browser's pop-ups. */}
      <form id="auth-form" className="flex flex-col gap-4" onSubmit={handleSubmit} noValidate>
        <div className="flex flex-col gap-2">
          <Label htmlFor="email">Email</Label>
          <Input
            id="email"
            type="email"
            autoComplete="email"
            placeholder="you@sru.edu"
            maxLength={MAX_EMAIL}
            value={email}
            onChange={(e) => setEmail(e.target.value)}
            required
            autoFocus
          />
        </div>

        {isRegister && (
          <div className="flex flex-col gap-2">
            <Label htmlFor="username">Username</Label>
            <Input
              id="username"
              type="text"
              autoComplete="username"
              value={username}
              onChange={(e) => setUsername(e.target.value)}
              minLength={MIN_USERNAME}
              maxLength={MAX_USERNAME}
              required
            />
          </div>
        )}

        <div className="flex flex-col gap-2">
          <Label htmlFor="password">Password</Label>
          <div className="relative">
            <Input
              id="password"
              type={showPassword ? 'text' : 'password'}
              autoComplete={isRegister ? 'new-password' : 'current-password'}
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              aria-describedby={isRegister ? 'password-hint' : undefined}
              className="pr-16"
              required
            />
            <button
              type="button"
              className="password-toggle absolute inset-y-1 right-1 cursor-pointer rounded px-2.5 text-xs font-semibold tracking-wider text-muted-foreground transition-colors duration-150 hover:bg-accent hover:text-foreground"
              onClick={() => setShowPassword((s) => !s)}
              // A name that says what it does, not just "SHOW". The name changes, so no aria-pressed too.
              aria-label={showPassword ? 'Hide password' : 'Show password'}
              aria-controls="password"
            >
              {showPassword ? 'HIDE' : 'SHOW'}
            </button>
          </div>
          {isRegister && (
            <small id="password-hint" className="text-xs text-muted-foreground">
              At least {MIN_PASSWORD} characters ({passwordLength(password)} so far). Spaces and special characters are accepted.
            </small>
          )}
        </div>

        {isRegister && (
          <div className="flex flex-col gap-2">
            <Label htmlFor="confirm-password">Confirm password</Label>
            <Input
              id="confirm-password"
              type={showPassword ? 'text' : 'password'}
              autoComplete="new-password"
              value={confirmPassword}
              onChange={(e) => setConfirmPassword(e.target.value)}
              required
            />
          </div>
        )}

        {error && (
          <Alert variant="destructive" role="alert">
            <CircleAlert aria-hidden="true" />
            {error}
          </Alert>
        )}

        <Button type="submit" size="lg" disabled={submitting}>
          {submitting ? 'Please wait…' : isRegister ? 'Sign up' : 'Log in'}
        </Button>
      </form>

      <div className="flex items-center gap-3 text-xs text-muted-foreground uppercase before:h-px before:flex-1 before:bg-border after:h-px after:flex-1 after:bg-border">
        or
      </div>

      <Button variant="outline" size="lg" onClick={onGuest}>
        Continue as guest
      </Button>

      <p className="text-center text-sm text-muted-foreground">
        {isRegister ? 'Already have an account?' : "Don't have an account?"}{' '}
        <Button variant="link" onClick={() => switchMode(isRegister ? 'login' : 'register')}>
          {isRegister ? 'Log in' : 'Sign up'}
        </Button>
      </p>
    </AuthLayout>
  );
}
