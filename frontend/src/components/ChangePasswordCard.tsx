import { useState, type FormEvent } from 'react';
import { CheckCircle2, CircleAlert, Eye, EyeOff, KeyRound, Loader2 } from 'lucide-react';
import { changePassword } from '../api/auth';
import { isSessionExpired } from '../api/client';
import { validateNewPassword, validateTwoStepCode } from '../validation';
import { Alert } from '@/components/ui/alert';
import { Button } from '@/components/ui/button';
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card';
import { Input } from '@/components/ui/input';
import { Label } from '@/components/ui/label';
import TwoStepCodeField from '@/components/TwoStepCodeField';

interface Props {
  /** The session ended some other way (401): show the login page. */
  onLogout: () => void;
  /** Two-step verification is on, so the backend also wants a code from the app or a recovery code. */
  needsCode?: boolean;
}

/**
 * Account page card: change your password. Asks for the current one (the backend checks it again)
 * and the new one twice, plus a two-step code when that's on. Afterwards you stay signed in here
 * and are signed out everywhere else.
 */
export default function ChangePasswordCard({ onLogout, needsCode = false }: Props) {
  const [current, setCurrent] = useState('');
  const [next, setNext] = useState('');
  const [confirm, setConfirm] = useState('');
  const [code, setCode] = useState('');
  const [showPasswords, setShowPasswords] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [saved, setSaved] = useState(false);

  // Checks the fields, then asks the backend to change the password. A 401 means the session is gone.
  async function handleSubmit(event: FormEvent) {
    event.preventDefault();
    if (saving) return;
    setSaved(false);
    // Checked here first for instant feedback; the backend checks all of it again, plus the
    // breached-password check.
    if (current === '') {
      setError('Enter your current password.');
      return;
    }
    const problem = validateNewPassword(next);
    if (problem) {
      setError(problem);
      return;
    }
    if (next !== confirm) {
      setError("The new passwords don't match.");
      return;
    }
    if (next === current) {
      setError('Your new password must be different from your current one.');
      return;
    }
    // A code that can't be right (letters in an app code, too long) is caught here instead of
    // using up one of the backend's few allowed guesses.
    const codeProblem = needsCode ? validateTwoStepCode(code) : null;
    if (codeProblem) {
      setError(codeProblem);
      return;
    }
    setSaving(true);
    setError(null);
    try {
      if (needsCode) await changePassword(current, next, code);
      else await changePassword(current, next);
      setCurrent('');
      setNext('');
      setConfirm('');
      setCode('');
      setSaved(true);
    } catch (err) {
      if (isSessionExpired(err)) {
        onLogout();
        return;
      }
      // An app code can't be used twice and a recovery code may be used up, so start the code fresh.
      setCode('');
      setError(err instanceof Error ? err.message : "Couldn't change your password. Try again.");
    } finally {
      setSaving(false);
    }
  }

  const type = showPasswords ? 'text' : 'password';

  return (
    <Card>
      <CardHeader>
        <CardTitle id="change-password-title">Change password</CardTitle>
        <CardDescription>
          At least 15 characters. A few random words works well. You&apos;ll be signed out on your other devices.
        </CardDescription>
      </CardHeader>
      <CardContent>
        <form className="flex max-w-md flex-col gap-4" onSubmit={handleSubmit} aria-labelledby="change-password-title" noValidate>
          <div className="flex flex-col gap-2">
            <Label htmlFor="current-password">Current password</Label>
            <Input id="current-password" type={type} autoComplete="current-password" value={current}
              onChange={(e) => setCurrent(e.target.value)} required />
          </div>
          <div className="flex flex-col gap-2">
            <Label htmlFor="new-password">New password</Label>
            <Input id="new-password" type={type} autoComplete="new-password" value={next}
              onChange={(e) => setNext(e.target.value)} required />
          </div>
          <div className="flex flex-col gap-2">
            <Label htmlFor="confirm-password">Confirm new password</Label>
            <Input id="confirm-password" type={type} autoComplete="new-password" value={confirm}
              onChange={(e) => setConfirm(e.target.value)} required />
          </div>
          {needsCode && (
            <TwoStepCodeField id="change-password-code" value={code} onChange={setCode} />
          )}
          <div>
            <Button type="button" variant="ghost" size="sm" aria-pressed={showPasswords}
              onClick={() => setShowPasswords((s) => !s)}>
              {showPasswords ? <EyeOff aria-hidden="true" /> : <Eye aria-hidden="true" />}
              {showPasswords ? 'Hide passwords' : 'Show passwords'}
            </Button>
          </div>
          {error && (
            <Alert variant="destructive" role="alert">
              <CircleAlert aria-hidden="true" />
              {error}
            </Alert>
          )}
          {saved && (
            <Alert variant="success" role="status">
              <CheckCircle2 aria-hidden="true" />
              Password changed. You&apos;ve been signed out on your other devices.
            </Alert>
          )}
          <div>
            <Button type="submit" disabled={saving || (needsCode && code.trim() === '')}>
              {saving ? <Loader2 aria-hidden="true" className="animate-spin" /> : <KeyRound aria-hidden="true" />}
              {saving ? 'Saving…' : 'Change password'}
            </Button>
          </div>
        </form>
      </CardContent>
    </Card>
  );
}
