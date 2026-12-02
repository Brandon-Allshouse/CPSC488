import { useState, type FormEvent } from 'react';
import { CheckCircle2, CircleAlert, Loader2, Save } from 'lucide-react';
import { changeUsername, type User } from '../api/auth';
import { isSessionExpired } from '../api/client';
import { MAX_USERNAME, MIN_USERNAME, validateUsername } from '../validation';
import { Alert } from '@/components/ui/alert';
import { Button } from '@/components/ui/button';
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card';
import { Input } from '@/components/ui/input';
import { Label } from '@/components/ui/label';

interface Props {
  user: User;
  /** The username was changed: the rest of the app should show the new one. */
  onUserUpdated: (user: User) => void;
  /** The session ended some other way (401): show the login page. */
  onLogout: () => void;
}

/** Account page card: change your username. Needs your password, like the backend does. */
export default function ChangeUsernameCard({ user, onUserUpdated, onLogout }: Props) {
  const [username, setUsername] = useState(user.username);
  const [password, setPassword] = useState('');
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [saved, setSaved] = useState(false);

  // Checks the new name, then saves it and passes the updated user up so the header shows it.
  async function handleSubmit(event: FormEvent) {
    event.preventDefault();
    if (saving) return;
    setSaved(false);
    // Same rule as sign-up, checked here first for instant feedback; the backend checks again.
    const problem = validateUsername(username);
    if (problem) {
      setError(problem);
      return;
    }
    if (password === '') {
      setError('Enter your password to change your username.');
      return;
    }
    setSaving(true);
    setError(null);
    try {
      const updated = await changeUsername(username.trim(), password);
      onUserUpdated(updated);
      setUsername(updated.username);
      setPassword('');
      setSaved(true);
    } catch (err) {
      if (isSessionExpired(err)) {
        onLogout();
        return;
      }
      setError(err instanceof Error ? err.message : "Couldn't change your username. Try again.");
    } finally {
      setSaving(false);
    }
  }

  return (
    <Card>
      <CardHeader>
        <CardTitle id="change-username-title">Change username</CardTitle>
        <CardDescription>{MIN_USERNAME}-{MAX_USERNAME} characters: letters, numbers, or underscores. Others see it on the leaderboard.</CardDescription>
      </CardHeader>
      <CardContent>
        <form className="flex max-w-md flex-col gap-4" onSubmit={handleSubmit} aria-labelledby="change-username-title" noValidate>
          <div className="flex flex-col gap-2">
            <Label htmlFor="new-username">New username</Label>
            <Input
              id="new-username"
              autoComplete="username"
              maxLength={MAX_USERNAME}
              value={username}
              onChange={(e) => { setUsername(e.target.value); setSaved(false); }}
              required
            />
          </div>
          <div className="flex flex-col gap-2">
            <Label htmlFor="username-password">Password</Label>
            <Input
              id="username-password"
              type="password"
              autoComplete="current-password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              required
            />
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
              Username changed.
            </Alert>
          )}
          <div>
            <Button type="submit" disabled={saving || username.trim() === user.username}>
              {saving ? <Loader2 aria-hidden="true" className="animate-spin" /> : <Save aria-hidden="true" />}
              {saving ? 'Saving…' : 'Save username'}
            </Button>
          </div>
        </form>
      </CardContent>
    </Card>
  );
}
