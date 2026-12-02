import { lazy, Suspense, useEffect, useState } from 'react';
import { fetchCurrentUser, logout, type User } from './api/auth';
import { isRateLimited, isSessionExpired } from './api/client';
import { fetchMyInterests, saveMyInterests } from './api/feed';
import LoginPage from './pages/LoginPage';
import FeedPage from './pages/FeedPage';
import LoadingScreen from './components/PageLoading';

// Most visits go straight to the feed, so the interests picker is downloaded only when it's shown.
const InterestsPage = lazy(() => import('./pages/InterestsPage'));

// Who is using the app right now. Decides which page is shown.
type Session =
  | { kind: 'loading' } // still asking the backend whether there's a login cookie
  | { kind: 'anonymous' } // not logged in: show the login page
  | { kind: 'guest' } // chose "Continue as guest"; exists only in the browser, nothing saved
  | { kind: 'user'; user: User }; // logged in

/**
 * The whole app. Works out who's using it (logged in, guest or nobody) and shows the login page,
 * the interests picker or the feed.
 */
export default function App() {
  const [session, setSession] = useState<Session>({ kind: 'loading' });
  // Topic ids the feed is built from. null while a logged-in user's saved interests are loading.
  // Guests' interests only live here, so they're gone after a page reload.
  const [interests, setInterests] = useState<number[] | null>(null);
  const [editingInterests, setEditingInterests] = useState(false);
  // Set when a logged-in user's saved interests couldn't be loaded, so the picker says why it's empty.
  const [interestsNotice, setInterestsNotice] = useState<string | undefined>(undefined);

  // Signs the user in on this page and loads their saved interests, which decide picker or feed.
  function startUserSession(user: User) {
    setSession({ kind: 'user', user });
    setInterests(null);
    setInterestsNotice(undefined);
    // If loading fails, show the picker; saving there replaces whatever was stored, so say so.
    fetchMyInterests()
      .then(setInterests)
      .catch((err: unknown) => {
        // The session ended between the two requests: back to the login page.
        if (isSessionExpired(err)) {
          setSession({ kind: 'anonymous' });
          return;
        }
        // Rate limited: they're still saved, so say to wait rather than inviting a re-pick that
        // would replace them.
        setInterestsNotice(
          isRateLimited(err)
            ? "Too many requests right now, so your saved interests didn't load. Wait a minute, then refresh the page."
            : "Couldn't load your saved interests. Pick them again, or refresh the page to try again.",
        );
        setInterests([]);
      });
  }

  // On page load, restore an existing login. The session cookie is HttpOnly, so the page can't
  // see it directly and has to ask the backend. `cancelled` drops an answer that comes back after
  // the app was torn down (StrictMode runs this twice in development), so interests load once.
  useEffect(() => {
    let cancelled = false;
    fetchCurrentUser()
      .then((user) => {
        if (cancelled) return;
        if (user) startUserSession(user);
        else setSession({ kind: 'anonymous' });
      })
      .catch(() => {
        if (!cancelled) setSession({ kind: 'anonymous' });
      });
    return () => {
      cancelled = true;
    };
  }, []);

  // Ends the session on the server (signed-in users only) and goes back to the login page.
  async function handleLogout() {
    if (session.kind === 'user') {
      // Even if the request fails (e.g. backend down), still show the login page locally.
      await logout().catch(() => undefined);
    }
    setSession({ kind: 'anonymous' });
    setInterests(null);
    setEditingInterests(false);
  }

  // Back to the login page without a logout call: after deleting the account (the backend already
  // ended every session) or when a request says the session is gone (401).
  function showLoginPage() {
    setSession({ kind: 'anonymous' });
    setInterests(null);
    setEditingInterests(false);
  }

  // Saves picked topics (on the server for signed-in users) and shows the feed built from them.
  // Throws on failure so the interests page can show the message.
  async function handleSaveInterests(topicIds: number[]) {
    // Logged-in users' picks are saved on the server; guests' stay in the browser.
    let saved = topicIds;
    if (session.kind === 'user') {
      try {
        saved = await saveMyInterests(topicIds);
      } catch (err) {
        // An expired session can't save anything, so showing the error would only invite retries.
        if (isSessionExpired(err)) {
          showLoginPage();
          return;
        }
        throw err;
      }
    }
    setInterests(saved);
    setInterestsNotice(undefined);
    setEditingInterests(false);
  }

  switch (session.kind) {
    case 'loading':
      return <LoadingScreen />;
    case 'anonymous':
      return (
        <LoginPage
          onAuthenticated={startUserSession}
          onGuest={() => {
            setSession({ kind: 'guest' });
            setInterests([]);
          }}
        />
      );
    case 'guest':
    case 'user': {
      const user = session.kind === 'user' ? session.user : null;
      if (interests === null) {
        return <LoadingScreen />;
      }
      if (editingInterests || interests.length === 0) {
        return (
          <Suspense fallback={<LoadingScreen />}>
            <InterestsPage
              initial={interests}
              onSave={handleSaveInterests}
              onCancel={interests.length > 0 ? () => setEditingInterests(false) : undefined}
              isGuest={user === null}
              notice={interestsNotice}
            />
          </Suspense>
        );
      }
      return (
        <FeedPage
          // A new key when interests change makes React start a fresh feed.
          key={interests.join(',')}
          topicIds={interests}
          user={user}
          onEditInterests={() => setEditingInterests(true)}
          // Saving changes the interests, so the feed starts over with the new subject mixed in.
          onAddTopic={(topicId) => handleSaveInterests([...interests, topicId])}
          onLogout={handleLogout}
          onAccountDeleted={showLoginPage}
          // A new username from the Account page, so the header and menus show it right away.
          onUserUpdated={(updated) => setSession({ kind: 'user', user: updated })}
        />
      );
    }
  }
}
