import { useState, type FormEvent } from 'react';
import { CircleAlert, Loader2, Trash2 } from 'lucide-react';
import { deleteAccount } from '../api/auth';
import type { User } from '../api/auth';
import ChangePasswordCard from '@/components/ChangePasswordCard';
import ChangeUsernameCard from '@/components/ChangeUsernameCard';
import DailyGoalCard from '@/components/DailyGoalCard';
import LeaderboardVisibilityCard from '@/components/LeaderboardVisibilityCard';
import TwoStepCard from '@/components/TwoStepCard';
import TwoStepCodeField from '@/components/TwoStepCodeField';
import { isSessionExpired } from '../api/client';
import PageLayout, { type PageNavigation } from '@/components/layout/PageLayout';
import { Alert } from '@/components/ui/alert';
import { Button } from '@/components/ui/button';
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card';
import { Input } from '@/components/ui/input';
import { Label } from '@/components/ui/label';
import { monthYear } from '@/lib/activity';
import { validateTwoStepCode } from '../validation';

interface Props extends PageNavigation {
  /** The account is gone (and so are its sessions): show the login page. */
  onAccountDeleted: () => void;
  /** The username was changed: show the new one everywhere. */
  onUserUpdated?: (user: User) => void;
}

/** Account: who you're signed in as, changing the username or password, and deleting the account. Signed-in users only. */
export default function AccountPage({ onAccountDeleted, onUserUpdated, ...navigation }: Props) {
  const { user, onLogout } = navigation;
  const [password, setPassword] = useState('');
  const [showPassword, setShowPassword] = useState(false);
  const [code, setCode] = useState('');
  const [confirmed, setConfirmed] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // Set by the two-step card once it knows; until then nothing asks for a code.
  const [mfaEnabled, setMfaEnabled] = useState(false);
  const codeMissing = mfaEnabled && code.trim() === '';

  // Deletes the account after the password check. Only runs with the box ticked, a password typed
  // and, with two-step on, a code.
  async function handleDelete(event: FormEvent) {
    event.preventDefault();
    if (deleting || !confirmed || password === '' || codeMissing) return;
    // Caught here so a mistyped code doesn't use up one of the backend's few allowed guesses.
    const codeProblem = mfaEnabled ? validateTwoStepCode(code) : null;
    if (codeProblem) {
      setError(codeProblem);
      return;
    }
    setDeleting(true);
    setError(null);
    try {
      if (mfaEnabled) await deleteAccount(password, code);
      else await deleteAccount(password);
      onAccountDeleted();
    } catch (err) {
      // 401 means the session ended some other way; a wrong password or code is a 403 with a message.
      if (isSessionExpired(err)) {
        onLogout();
        return;
      }
      // An app code can't be used twice and a recovery code may be used up, so start the code fresh.
      setCode('');
      setError(err instanceof Error ? err.message : "Couldn't delete your account. Try again.");
      setDeleting(false);
    }
  }

  return (
    <PageLayout {...navigation} name="account" title="Account" description="Your sign-in details.">
      {user ? (
        <>
          <Card>
            <CardHeader>
              <CardTitle id="account-details-title">Your details</CardTitle>
            </CardHeader>
            <CardContent>
              <dl className="grid gap-3 text-sm sm:grid-cols-[10rem_1fr]" aria-labelledby="account-details-title">
                <dt className="text-muted-foreground">Username</dt>
                <dd className="font-medium">{user.username}</dd>
                <dt className="text-muted-foreground">Email</dt>
                <dd className="font-medium break-all">{user.email}</dd>
                <dt className="text-muted-foreground">Member since</dt>
                <dd className="font-medium">{monthYear(user.createdAt)}</dd>
              </dl>
            </CardContent>
          </Card>

          <ChangeUsernameCard user={user} onUserUpdated={onUserUpdated ?? (() => undefined)} onLogout={onLogout} />
          <ChangePasswordCard onLogout={onLogout} needsCode={mfaEnabled} />
          <DailyGoalCard onLogout={onLogout} />
          <LeaderboardVisibilityCard onLogout={onLogout} />
          <TwoStepCard onLogout={onLogout} onEnabledChange={setMfaEnabled} />

          <Card className="border-destructive/50">
            <CardHeader>
              <CardTitle id="delete-account-title" className="text-destructive">Delete account</CardTitle>
              <CardDescription>
                This deletes your account and everything in it for good: your interests, likes, watch history,
                playlists, Study notebook and notes, learning progress, quiz points, streak and daily goal. It can&apos;t be undone,
                and you&apos;ll be signed out everywhere.
              </CardDescription>
            </CardHeader>
            <CardContent>
              <form className="flex max-w-md flex-col gap-4" onSubmit={handleDelete} aria-labelledby="delete-account-title">
                <div className="flex flex-col gap-2">
                  <Label htmlFor="delete-password">Your password</Label>
                  <div className="relative">
                    <Input
                      id="delete-password"
                      type={showPassword ? 'text' : 'password'}
                      autoComplete="current-password"
                      value={password}
                      onChange={(e) => setPassword(e.target.value)}
                      className="pr-16"
                      required
                    />
                    <button
                      type="button"
                      className="password-toggle absolute inset-y-1 right-1 cursor-pointer rounded px-2.5 text-xs font-semibold tracking-wider text-muted-foreground transition-colors duration-150 hover:bg-accent hover:text-foreground"
                      onClick={() => setShowPassword((s) => !s)}
                      aria-label={showPassword ? 'Hide password' : 'Show password'}
                      aria-controls="delete-password"
                    >
                      {showPassword ? 'HIDE' : 'SHOW'}
                    </button>
                  </div>
                </div>
                {mfaEnabled && <TwoStepCodeField id="delete-code" value={code} onChange={setCode} />}
                <label className="flex cursor-pointer items-start gap-2 text-sm">
                  <input
                    id="delete-confirm"
                    type="checkbox"
                    className="mt-0.5 size-4 cursor-pointer accent-destructive"
                    checked={confirmed}
                    onChange={(e) => setConfirmed(e.target.checked)}
                  />
                  I understand my account and everything in it will be deleted for good.
                </label>
                {error && (
                  <Alert variant="destructive" role="alert">
                    <CircleAlert aria-hidden="true" />
                    {error}
                  </Alert>
                )}
                <div>
                  <Button type="submit" variant="destructive" disabled={deleting || !confirmed || password === '' || codeMissing}>
                    {deleting ? <Loader2 aria-hidden="true" className="animate-spin" /> : <Trash2 aria-hidden="true" />}
                    {deleting ? 'Deleting…' : 'Delete my account'}
                  </Button>
                </div>
              </form>
            </CardContent>
          </Card>
        </>
      ) : (
        <Card>
          <CardContent className="py-6 text-sm text-muted-foreground">
            Guests don&apos;t have an account. Log in to see yours.
          </CardContent>
        </Card>
      )}
    </PageLayout>
  );
}
