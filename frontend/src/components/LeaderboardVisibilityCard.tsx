import { useEffect, useRef, useState } from 'react';
import { CircleAlert, Loader2 } from 'lucide-react';
import { ApiError } from '../api/client';
import { fetchLeaderboardVisibility, setLeaderboardVisibility } from '../api/leaderboard';
import { Alert } from '@/components/ui/alert';
import { Button } from '@/components/ui/button';
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card';

interface Props {
  /** The session ended some other way (401): show the login page. */
  onLogout: () => void;
}

/**
 * Account page card: "Show me on the leaderboard". On by default. Turned off, nobody else sees
 * you on the leaderboard, but you still see your own place there. Saved as soon as it's clicked.
 */
export default function LeaderboardVisibilityCard({ onLogout }: Props) {
  // null until loaded
  const [show, setShow] = useState<boolean | null>(null);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [saved, setSaved] = useState(false);
  const mounted = useRef(true);
  // Bumped by "Try again" after a failed load, which runs the load below again.
  const [loadTries, setLoadTries] = useState(0);

  // Loads the saved setting. The mounted flag drops answers that arrive after the card is gone.
  useEffect(() => {
    mounted.current = true;
    setError(null);
    fetchLeaderboardVisibility()
      .then((value) => mounted.current && setShow(value))
      .catch((err) => mounted.current && fail(err, "Couldn't load this setting."));
    return () => void (mounted.current = false);
  }, [loadTries]);

  // A 401 means the session ended, so go to the login page; otherwise show the error.
  // Offline errors get our fallback, since "Couldn't reach BrainFeed" alone doesn't say what failed.
  function fail(err: unknown, fallback: string) {
    if (err instanceof ApiError && err.status === 401) {
      onLogout();
      return;
    }
    setError(err instanceof ApiError && err.status !== 0 ? err.message : fallback);
  }

  // Saves the new value right away and shows what the server saved, not what was clicked.
  async function toggle(next: boolean) {
    if (saving) return;
    setSaving(true);
    setSaved(false);
    setError(null);
    try {
      const value = await setLeaderboardVisibility(next);
      if (!mounted.current) return;
      setShow(value);
      setSaved(true);
    } catch (err) {
      if (mounted.current) fail(err, "Couldn't save this setting. Try again.");
    } finally {
      if (mounted.current) setSaving(false);
    }
  }

  return (
    <Card>
      <CardHeader>
        <CardTitle id="leaderboard-visibility-title">Leaderboard</CardTitle>
        <CardDescription>Turn this off and others won&apos;t see you on the leaderboard. You&apos;ll still see your own place.</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-3">
        <label className="flex cursor-pointer items-center gap-2 text-sm">
          <input
            type="checkbox"
            className="size-4 cursor-pointer accent-primary"
            checked={show ?? true}
            disabled={show === null || saving}
            onChange={(e) => void toggle(e.target.checked)}
          />
          Show me on the leaderboard
          {saving && <Loader2 aria-hidden="true" className="size-4 animate-spin text-muted-foreground" />}
        </label>
        {saved && show !== null && (
          <p className="text-sm text-muted-foreground" role="status">
            {show ? 'Saved. Others can see you on the leaderboard.' : 'Saved. Only you can see your place on the leaderboard.'}
          </p>
        )}
        {error && (
          <Alert variant="destructive" role="alert">
            <CircleAlert aria-hidden="true" />
            <span>{error}</span>
            {show === null && (
              <Button variant="outline" size="sm" onClick={() => setLoadTries((n) => n + 1)}>
                Try again
              </Button>
            )}
          </Alert>
        )}
      </CardContent>
    </Card>
  );
}
