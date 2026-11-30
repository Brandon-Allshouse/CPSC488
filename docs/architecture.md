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
`brainfeed_<volume>`).

| Service | Image | What it does | Networks |
|---|---|---|---|
| `db` | `postgres:18` | The database. Data in the `brainfeed-pgdata` volume | `data` |
| `backend` | built from `backend/Dockerfile` | The Java API, as the non-root `app` user with a read-only filesystem and no Linux capabilities. Security log in the `backend-logs` volume | `data`, `web`, `llm` |
| `frontend` | `node:24-trixie-slim` | Runs `npm install` then the Vite dev server, with `./frontend` mounted live | `web` |
| `ollama` | `ollama/ollama` (pinned tag) | Runs the model. Models in the `ollama-models` volume | `llm` |
| `ollama-pull` | same as `ollama` | Downloads the model once, then exits | `llm` |
| `pgadmin` | `dpage/pgadmin4:9` | Optional DB browser, only with `--profile tools` | `data` |
| `backend-tests` | `maven:3.9.15-eclipse-temurin-25` | Runs `mvn -B clean test`, only with `docker compose run` | `data` |

The three networks keep the layers apart:

- `data`: database and backend (plus pgAdmin and the test runner, which need the database).
- `web`: backend and frontend.
- `llm`: backend and Ollama.

The backend is the only service on more than one network, so the frontend container has no route
to Postgres or Ollama even if someone points code at them. Host ports are bound to `127.0.0.1`
only, so nothing is reachable from the network. `db`, `backend` and `ollama` have healthchecks
(`docker compose ps` shows them), and every long-running service's logs are capped at 3 files of
10 MB (`x-logging`).

## Backend packages

All code is under `backend/src/main/java/edu/cpsc488/brainfeed/`.

| Package | What it owns |
|---|---|
| (top level) | `App` (reads settings, wires every controller, starts Javalin, and `App.configure`: JSON, body size cap, security headers, CSRF check, error responses), `ApiException`, `ClientIp` (real client IP from `X-Forwarded-For`), `DotEnv`, `RequestBodies` (strict JSON parsing) |
| `auth/` | Sign-up, login, sessions, Argon2id hashing with the pepper, password policy and breach check, login throttling, the security log and its file |
| `db/` | `Database`: the connection pool, running the schema file (`R__schema.sql`) through Flyway on startup, and `inTransaction` |
| `feed/` | Topics, interests, the video feed, thumbs up/down, playlists, the YouTube client and `FeedRefresher` |
| `saved/` | The Study notebook: saved videos and notes |
| `learning/` | Learning progress on notebook videos: statuses, review dates, CSV export |
| `history/` | Watch history (newest 25 plays per user) |
| `study/` | AI summaries and quizzes: the prompt, output checks, the work queue, and checking quiz answers |
| `progress/` | Quiz scoring (first answers, points, streaks) and the leaderboard |
| `review/` | "Review what you missed": the missed-questions list and retries (clears only; retries never score) |
| `topics/` | Adding typed topics (name rules, matching, denylist, subject guess, limits) and their AI review |
| `llm/` | The `Llm` interface, `OllamaClient`, and `UntrustedText` cleaning for text going into and out of the model |
| `admin/` | Admin endpoints: stats, user and video bans, AI topic removal, the action log, the security log viewer |
| `export/` | The admin audit log CSV download and the shared `CsvFile` cell escaping |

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
     `Cache-Control: no-store`, and HSTS when `COOKIE_SECURE=true`);
   - for POST, PUT, PATCH and DELETE, rejects anything that isn't `Content-Type: application/json`
     (415) and any `Origin` not in `ALLOWED_ORIGINS` (403, logged as `cross_site_write`).
4. **Admin check.** Routes under `/api/admin/*` also go through `AdminController.requireAdmin`,
   which checks the session and the `is_admin` flag.
5. **Controller.** The handler finds the user with `AuthController.currentUser(ctx)` (from the
   session cookie, never from the request), validates path params, and parses any body with
   `RequestBodies.parse`, which turns bad JSON and unknown fields into a 400.
6. **Repository.** SQL runs as `PreparedStatement`s with `?` placeholders on the HikariCP pool
   (at most 10 connections). Anything with a per-user limit runs in `Database.inTransaction` and
   locks the owning row first, so parallel requests can't overshoot the limit.
7. **Response.** JSON from Jackson. An `ApiException` becomes `{ "error": "..." }` with its status;
   any other exception is logged and the client gets a generic 500.

The routes and their request and response shapes are in [api.md](api.md).

## Background work

Each job runs on its own single daemon thread, started in `App.main`.

| Thread | Class | What it does |
|---|---|---|
| `feed-refresher` | `feed/FeedRefresher` | At startup and then every hour, re-searches up to 3 topics that haven't been refreshed in 7 days (picked topics first). The same thread also runs on-demand searches for topics that have never been searched, when someone opens the feed for them or adds a typed topic. Only runs when `YOUTUBE_API_KEY` is set |
| `study-writer` | `study/StudyGenerator` | Loads the model at startup (warm-up), then writes summaries and quizzes one video at a time from a priority queue: videos someone pressed play on go first, feed-page prefetches after. For each video it first tries the captions with yt-dlp (`study/TranscriptFetcher`) and falls back to the description |
| `topic-reviewer` | `topics/TopicReviewer` | Reviews each typed topic with the LLM: moves it, improves its YouTube search, or removes it. At startup it re-queues topics still waiting (`reviewed_at IS NULL`) and re-reviews ones placed by an older review version (`review_version` below `TopicReviewer.REVIEW_VERSION`); a re-review never removes a topic (see [ai-features.md](ai-features.md#re-reviews)) |

### YouTube quota

The free quota is 10,000 units a day and each search costs 100, so `FeedRefresher` is careful.
Searches ask for any length and any category with strict safe search (see `YouTubeClient.searchUrl`
for why the old short-only, Education-category filters were dropped).

- **New topics:** when the feed is opened for topics that have never been searched, up to 5 of
  them are searched right away. The feed says "Finding videos for these topics..." and polls
  every 3 seconds for up to a minute.
- **Refresh:** every hour, up to 3 topics not refreshed in a week.
- **Budget:** both share 80 searches (8,000 units) per 24 hours, counted from the database, so a
  restart doesn't reset it. After a YouTube error (usually quota or a bad key), new-topic
  searches pause for 15 minutes.
- Typed topics nobody follows aren't refreshed.
- Each search is followed by one length lookup for its videos (1 unit for all 50), and each new AI
  summary costs 1 unit for the video's description. So 80 searches are about 8,080 units.

The feed itself is served from the `videos` table, so scrolling never spends quota.

The LLM jobs and their limits are covered in [ai-features.md](ai-features.md).

## Frontend

A single-page React app with no router. `App.tsx` decides between the login page, the interests
picker and the feed based on the session (loading, anonymous, guest or user). `FeedPage.tsx` holds
a `view` state (`feed`, `liked` for Your videos, `history`, `leaderboard`, `admin`) and renders the
matching page, passing each one the same `navigation` callbacks.

| Folder | What's in it |
|---|---|
| `src/pages/` | One component per screen: `LoginPage`, `InterestsPage`, `FeedPage`, `YourVideosPage`, `WatchHistoryPage`, `LeaderboardPage`, `AdminPage` |
| `src/components/` | Pieces used by the pages (`VideoCard`, `StudyBox`, `SaveMenu`, `TopicFinder`, `StudyNotebook`, `LearningProgressPanel`, ...) |
| `src/components/layout/` | `PageLayout` (every signed-in page) and `AuthLayout` (login and interests) |
| `src/components/ui/` | shadcn/ui building blocks, copied in as source |
| `src/api/` | One typed module per backend area, all calling `request()` in `client.ts` |
| `src/lib/` | Small helpers: dates, progress numbers, theme, notebook search and download, topic matching |
| `src/styles/index.css` | Color tokens, fonts and animations |

Guests' interests live only in React state, and their thumbs in `localStorage` (`lib/guestVotes.ts`,
sent along with each feed request). Everything else a user owns comes from the backend.
More on the UI, and how to add a page, is in [frontend.md](frontend.md).
