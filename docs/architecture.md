# Architecture

How BrainFeed fits together: the layers, the Docker setup, what each backend package owns, what
happens to a request, and what runs in the background. For setup and day-to-day commands, see the
[README](../README.md).

## Layers

There are three layers, and each one only talks to the one next to it:

```
Browser
  │  http://localhost:5173
  ▼
frontend (Vite dev server, React app)
  │  /api/... forwarded by the Vite proxy
  ▼
backend (Javalin, port 7070) ───────────▶ ollama (LLM, no host port)
  │  JDBC (HikariCP pool)
  ▼
db (PostgreSQL 18, port 5432 on 127.0.0.1 only)
```

- The frontend never talks to the database or to Ollama. Every call goes through `/api` on the
  backend, using `request()` in `frontend/src/api/client.ts`.
- Only the backend has the database password and the YouTube key.
- Ollama has no login, so it gets no host port at all.

The why is security: if the frontend (or a bug in it) could reach the database or the LLM, all the
checks in the backend would be optional. [SECURITY.md](../SECURITY.md), "Architecture and trust
boundaries", has the full reasoning.

## Docker services and networks

Everything runs from `docker-compose.yml` (project name `brainfeed`, so volumes are named
`brainfeed_<volume>`). Every image except the Maven one is pinned to a tag and a digest (see
"Dependency updates" in the README).

| Service | Image | What it does | Networks |
|---|---|---|---|
| `db` | `postgres:18` | The database, with a read-only filesystem and only the capabilities its entrypoint needs. Data in the `brainfeed-pgdata` volume | `data` |
| `backend` | built from `backend/Dockerfile` | The Java API, as the non-root `app` user with a read-only filesystem and no Linux capabilities. Security log in the `backend-logs` volume | `data`, `web`, `llm` |
| `frontend-init` | `node:24-trixie-slim` | One-shot, before `frontend`: hands the `node_modules` volume (and any root-owned files in `./frontend`) to the `node` user, with only the `CHOWN` capability | none |
| `frontend` | `node:24-trixie-slim` | Runs `npm install` then the Vite dev server as the non-root `node` user, with `./frontend` mounted live | `web` |
| `ollama` | `ollama/ollama` (pinned tag) | Runs the model, with a read-only filesystem and no Linux capabilities. Models in the `ollama-models` volume | `llm` |
| `ollama-pull` | same as `ollama` | Downloads the model once, then exits | `llm` |
| `pgadmin` | `dpage/pgadmin4:9.19` | Optional DB browser, only with `--profile tools`. Listens on 5050 inside the container too, so it needs no capabilities | `data` |
| `backend-tests` | `maven:3.9.15-eclipse-temurin-25` | Runs `mvn -B clean test`, only with `docker compose run` | `data` |

The three networks keep the layers apart:

- `data`: database and backend (plus pgAdmin and the test runner, which need the database).
- `web`: backend and frontend.
- `llm`: backend and Ollama.

The backend is the only service on more than one network, so the frontend container has no route
to Postgres or Ollama even if someone points code at them. Host ports are bound to `127.0.0.1`
only, so nothing is reachable from the network. `db`, `backend`, `ollama`, `frontend` and
`pgadmin` have healthchecks (`docker compose ps` shows them), and every long-running service's
logs are capped at 3 files of 10 MB (`x-logging`). Every service drops the Linux capabilities it
doesn't need and sets `no-new-privileges`, and the long-running ones have a process limit;
`backend` (2 GB) and `db` (1 GB) also have memory limits. SECURITY.md, "Injection and web
security", lists each one.

## Backend packages

All code is under `backend/src/main/java/edu/cpsc488/brainfeed/`.

| Package | What it owns |
|---|---|
| (top level) | `App` (reads settings, wires every controller, starts Javalin, and `App.configure`: JSON, body size cap, security headers, CSRF check, error responses), `ApiException`, `ClientIp` (real client IP from `X-Forwarded-For`), `DotEnv`, `RequestBodies` (strict JSON parsing), `RequestLimit` (per-minute request limits per IP and per account) |
| `auth/` | Sign-up, login, sessions, two-step verification (TOTP codes, recovery codes, the encrypted secret and the QR code: `Mfa`, `MfaController`, `MfaRepository`), changing your password or username, deleting your own account, Argon2id hashing with the pepper, password policy and breach check, login throttling, the security log and its file |
| `db/` | `Database`: the connection pool, running the schema file (`R__schema.sql`) through Flyway on startup, and `inTransaction` |
| `feed/` | Topics, interests, the video feed, thumbs up/down, playlists, the YouTube client and `FeedRefresher` |
| `reading/` | Quick reads: `WikipediaClient` (Wikipedia's API), `ReadingText` (cleaning its text), `ReadingRefresher` (the background lookups) and `/api/readings` |
| `saved/` | The Study notebook: saved videos and notes |
| `learning/` | Learning progress on notebook videos: statuses, review dates, CSV export |
| `history/` | Watch history (newest 25 plays per user) |
| `study/` | AI summaries and quizzes: the prompt, output checks, the work queue, checking quiz answers, and users' reports of wrong quizzes |
| `progress/` | Quiz scoring (first answers, points, streaks), the leaderboard and its "Show me on the leaderboard" setting |
| `review/` | "Review what you missed": the missed-questions list and retries (clears only; retries never score) |
| `topics/` | Adding typed topics (name rules, matching, denylist, subject guess, limits) and their AI review |
| `llm/` | The `Llm` interface, `OllamaClient`, and `UntrustedText` cleaning for text going into and out of the model |
| `admin/` | Admin endpoints: stats, user and video bans, AI topic removal, the action log, the security log viewer |
| `export/` | The admin audit log CSV download and the shared `CsvFile` cell escaping |
| `privacy/` | `IpRetention`: clears stored IP addresses after 90 days |

Most features follow the same shape: a `*Controller` with a `register(RoutesConfig)` method that
`App.main` calls, and a `*Repository` that holds the SQL. A few have extra classes where there's
logic worth testing on its own (`LearningProgressService`, `StudyParser`, `TopicMatcher`, ...).

## What happens to a request

Take `PUT /api/me/playlists/3/videos/dQw4w9WgXcQ` from a signed-in user:

1. **Vite proxy.** The browser sends it to `localhost:5173`. Vite forwards anything under `/api`
   to `http://backend:7070` and adds `X-Forwarded-For` (`frontend/vite.config.ts`). The browser
   only ever sees one origin, so the session cookie is sent and no CORS setup is needed.
2. **Client IP.** Javalin's IP resolver calls `ClientIp`, which only believes `X-Forwarded-For`
   from `TRUSTED_PROXIES` (Docker sets that to the frontend container). `ctx.ip()` is then the
   real client everywhere: rate limits, the security log, the admin page.
3. **The `before` handler** in `App.configure` runs on every route:
   - sets the security headers (`Content-Security-Policy`, `X-Frame-Options`, `nosniff`,
     `Cache-Control: no-store`, `Cross-Origin-Resource-Policy: same-origin`, and HSTS when
     `COOKIE_SECURE=true`);
   - for POST, PUT, PATCH and DELETE, rejects anything that isn't `Content-Type: application/json`
     (415) and any `Origin` not in `ALLOWED_ORIGINS` (403, logged as `cross_site_write`).
4. **Admin check.** Routes under `/api/admin/*` also go through `AdminController.requireAdmin`,
   which checks the session and the `is_admin` flag.
5. **Controller.** The handler finds the user with `AuthController.currentUser(ctx)` (from the
   session cookie, never from the request), validates path params, and parses any body with
   `RequestBodies.parse`, which turns bad JSON and unknown fields into a 400.
6. **Repository.** SQL runs as `PreparedStatement`s with `?` placeholders on the HikariCP pool
   (at most `DB_POOL_SIZE` connections, 10 by default). Anything with a per-user limit runs in `Database.inTransaction` and
   locks the owning row first, so parallel requests can't overshoot the limit.
7. **Response.** JSON from Jackson. An `ApiException` becomes `{ "error": "..." }` with its status;
   any other exception is logged and the client gets a generic 500. If the cause is the database
   being unreachable (`Database.isUnreachable`), it's a 503 with a "try again" message instead;
   the connection pool waits at most 5 s for a connection and reconnects once the database is back.

The routes and their request and response shapes are in [api.md](api.md).

## Background work

Each job runs on its own single daemon thread, started in `App.main`.

| Thread | Class | What it does |
|---|---|---|
| `feed-refresher` | `feed/FeedRefresher` | At startup and then every hour, re-searches up to 3 topics that haven't been refreshed in 7 days (picked topics first). The same thread also runs on-demand searches for topics that have never been searched, when someone opens the feed for them or adds a typed topic. Only runs when `YOUTUBE_API_KEY` is set |
| `study-writer` | `study/StudyGenerator` | Loads the model at startup (warm-up), then writes summaries and quizzes one video at a time from a priority queue: videos someone pressed play on go first, feed-page prefetches after. For each video it first tries the captions with yt-dlp (`study/TranscriptFetcher`) and falls back to the description |
| `reading-refresher` | `reading/ReadingRefresher` | At startup and then every 10 minutes, looks up the Wikipedia article for up to 20 topics: ones an admin asked to refresh first, then never looked up (picked ones before the rest), then found articles and misses older than 30 days. Off when `WIKIPEDIA_READINGS=false` |
| `ip-retention` | `privacy/IpRetention` | At startup and then once a day, clears sign-up, last-login and admin action IP addresses written more than 90 days ago (`IpRetention.KEEP`; see [database.md](database.md#ip-addresses)). A failed run is logged and tried again the next day |
| `topic-reviewer` | `topics/TopicReviewer` | Reviews each typed topic with the LLM: moves it, improves its YouTube search, or removes it. Until it passes, only the topic's followers see it; one it can't clear is held for an admin. At startup it re-queues topics still waiting (`reviewed_at IS NULL`) and re-reviews ones placed by an older review version (`review_version` below `TopicReviewer.REVIEW_VERSION`); a re-review never removes a topic (see [ai-features.md](ai-features.md#re-reviews)) |

### YouTube quota

The free quota is 10,000 units a day and each search costs 100, so `FeedRefresher` is careful.
Searches ask for any length and any category with strict safe search (see `YouTubeClient.searchUrl`
for why the old short-only, Education-category filters were dropped).

- **New topics:** when the feed is opened for topics that have never been searched, up to 5 of
  them are searched right away. The feed says "Finding videos for these topics..." and polls
  every 3 seconds for up to a minute.
- **Refresh:** every hour, up to 3 topics not refreshed in a week.
- **Budget:** both share 80 searches (8,000 units) per 24 hours. Every search, failed ones too,
  is logged in the `youtube_searches` table before it's sent and the budget is counted from
  there, so a restart doesn't reset it and deleting a searched topic doesn't give it back. After a YouTube error (usually quota or a bad key), new-topic
  searches pause for 15 minutes.
- Typed topics nobody follows aren't refreshed.
- Each search is followed by one length lookup for its videos (1 unit for all 50), and each new AI
  summary costs 1 unit for the video's description. So 80 searches are about 8,080 units.

The feed itself is served from the `videos` table, so scrolling never spends quota.

### Wikipedia Quick reads

Each topic can have a Quick read: the opening of its Wikipedia article, shown in the feed after
every 5 videos. `WikipediaClient` uses Wikipedia's official API (`api.php`, `prop=extracts` as
plain text), which is how Wikimedia wants programs to read the site; nothing is scraped from
HTML pages. The text is CC BY-SA 4.0, so every card credits Wikipedia, links the article and the
license, and says it was shortened.

- **Finding the article.** A subject (Math) is looked up by its exact title, also in sentence case
  ("First Aid" -> "First aid"), following Wikipedia's redirects ("Oceans" -> "Ocean"). A sub-topic
  is searched with its subject ("Python Programming"), so it finds the language, not the snake.
  Either way the other method is the fallback. A search result is only used if its title *is*
  the topic (ignoring case, plurals and a "(qualifier)"): "Weather and Climate" found "Extreme
  weather", and no card beats a wrong card. Disambiguation pages and stubs under 80 characters
  are skipped. When a seeded topic's name finds the wrong article or none ("Space" finds the
  physics idea of space), set `topics.wikipedia_title` in the `wanted` list in `R__schema.sql`
  ("Outer space"); that title is then looked up exactly, with no search. Adding, changing or
  removing one deletes the stored reading, so the next run fetches the right one.
- **Pace.** Wikimedia allows 10 requests a minute from clients it can't identify and 200 with a
  proper User-Agent (mediawiki.org, "Wikimedia APIs/Rate limits"). Requests go one at a time, 7
  seconds apart, so we stay under even the strict limit; a 429, a `ratelimited` error or
  `maxlag` pauses lookups for as long as Wikipedia asks (1 minute to 1 hour), other errors for 15
  minutes. With 20 topics a run every 10 minutes, the first fill of the 137 seeded topics (Explore
  is skipped) takes about an hour and ten minutes. Set `WIKIPEDIA_CONTACT` so Wikimedia can reach whoever runs the server.
  A lookup that fails with a bug is logged and stored as a miss, so it can't block the topics
  after it.
- **Storage.** `topic_readings` keeps one row per looked-up topic, including misses, so a topic
  with no fitting article isn't asked about again for 30 days. Found ones are also refreshed
  every 30, so a vandalized opening doesn't stay long (see SECURITY.md gap 22).
- **Admin controls.** An admin's "Refresh" only sets `topic_readings.refresh_requested`; the next
  run takes those first, so the request itself never reaches Wikipedia. "Hide" sets
  `topics.reading_hidden`, which `/api/readings` leaves out and refreshes don't touch.

The LLM jobs and their limits are covered in [ai-features.md](ai-features.md).

## Frontend

A single-page React app with no router. `App.tsx` decides between the login page, the interests
picker and the feed based on the session (loading, anonymous, guest or user). `FeedPage.tsx` holds
a `view` state (`feed`, `liked` for Your videos, `history`, `leaderboard`, `admin`, `account`) and renders the
matching page, passing each one the same `navigation` callbacks.

| Folder | What's in it |
|---|---|
| `src/pages/` | One component per screen: `LoginPage`, `InterestsPage`, `FeedPage`, `YourVideosPage`, `WatchHistoryPage`, `LeaderboardPage`, `AdminPage`, `AccountPage` |
| `src/components/` | Pieces used by the pages (`VideoCard`, `StudyBox`, `SaveMenu`, `TopicFinder`, `StudyNotebook`, `LearningProgressPanel`, ...) |
| `src/components/admin/` | Pieces of the admin page: section boxes, forms, reported-quiz card, security log |
| `src/components/layout/` | `PageLayout` (every signed-in page) and `AuthLayout` (login and interests) |
| `src/components/ui/` | shadcn/ui building blocks, copied in as source |
| `src/hooks/` | One-job data hooks the feed uses (`useFeedPages`, `usePlaylists`, `useSavedVideos`, ...) |
| `src/api/` | One typed module per backend area, all calling `request()` in `client.ts` |
| `src/lib/` | Small helpers: dates, progress numbers, theme, notebook search and download, topic matching |
| `src/styles/index.css` | Color tokens, fonts and animations |

Guests' interests live only in React state, and their thumbs in `localStorage` (`lib/guestVotes.ts`,
sent along with each feed request). Everything else a user owns comes from the backend.
More on the UI, and how to add a page, is in [frontend.md](frontend.md).
