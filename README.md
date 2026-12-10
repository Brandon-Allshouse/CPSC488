# BrainFeed

CPSC 488 Software Engineering

Matthew Ryboth, Brody Scott, Brandon Allshouse, Madeline Foradori

## What this is

Most short-form video apps are built to keep you scrolling, not to teach you anything.
This project is our attempt at flipping that: same familiar scrolling feed, but built
around educational content instead of whatever an algorithm thinks will keep you hooked.
Think Duolingo mixed with TikTok, for any subject: the quick, swipeable feed of TikTok, plus
Duolingo's focus on actually learning and remembering things.

Users pick a few topics they're interested in (programming, history, biology, whatever)
and get a feed of videos that actually explain or teach something about those topics,
pulled mainly from YouTube (possibly TikTok/Instagram later on for extra content).

## Features

- Sign up for an account, or just browse as a guest
- Pick interests up front, change them whenever: a whole subject (Math), just part of it (Algebra 2),
  or every subject at once with "Select all subjects"
- Scrollable feed of educational videos, short clips and full-length lessons mixed, each showing its length.
  A "Length: Any / Shorts / Long" switch above the feed keeps just one kind (Shorts are up to a
  minute), remembered in your browser
- A feed that stays fresh and varied: signed-in users see videos they've already played or finished
  the quiz of after everything new, and no two videos from the same channel (or three from the same
  topic) come back to back when there's something else to put between them
- Keyboard shortcuts in the feed: ↓/↑ or J/K to move, and on the video in view L to like, D for
  "didn't like", S to open its save menu and Q to start its summary and quiz. Press ? (or the
  keyboard button beside the feed) for the list. They never fire while you're typing or a menu is open
- Thumbs up / down on videos, kept in a private list of liked and disliked videos where clicking a
  title takes you back to that video in your feed. The feed stops showing videos you disliked and
  shows less from their channels. Guests can vote too; their votes stay in the browser
- Quick reads: every few videos, a short read about a picked topic from one of five openly licensed
  sources, taking turns: the opening of its Wikipedia article, a Wikibooks textbook page, a
  Wikiversity lesson, the abstract of an arXiv paper that introduces it (science, math and
  computing topics), or the abstract of a well-cited open-access research work from OpenAlex (any
  field). Wiki cards show the page's lead picture from Wikimedia Commons when it's a free file,
  credited to its author with its license. Each card names its source, links its license and the
  full text. Looked up slowly in the background through each site's official API
- Save videos with the bookmark button: every account has a "Watch later" playlist, and you can make
  your own playlists. They're all on the "Your videos" page in the Profile menu
- A Study notebook: save videos to it from the same bookmark button, write a private note on each,
  search your notes, and download them as a text file. Open it from "Study notebook" in the
  Profile menu or the sidebar (it's the top section of Your videos, Saved tab)
- Preferences and history saved for registered users: a private watch history of the last 25 videos
  you pressed play on
- A new shuffle of your feed every visit, plus "Explore more subjects" suggestions you can add in
  one click
- A short summary and a 5-question quiz under every video, written from the video's captions (or its
  description when there are none) by a free AI model that runs on your own laptop (no API key, no cost).
  New quizzes mix 3 multiple-choice questions, a true-or-false statement and a fill-in-the-blank
  sentence with a word bank (the blank fills in once you answer); older quizzes stay multiple choice.
  It goes one question at a time (Back and Next, with how many you've answered) and ends with your
  score out of 5 and a way to review your answers. The summary and quiz sit beside the video on wide
  screens and scroll under it on narrow ones, so the video always stays in view. Quizzes written
  before the switch from 2 questions get 3 more added in the background the next time they're opened,
  so answers and points already earned keep pointing at the same questions
  Signed-in users can report one that's wrong with the small "Report" link under it
- Quiz scoring and a leaderboard: 10 points for each question you get right the first time, a daily
  streak, and a weekly and all-time top 20 with your own rank (signed-in users; guests can still
  check their answers). Turn off "Show me on the leaderboard" on the Account page to stay off the
  board for everyone else; you still see your own place
- Daily goal and streak freezes: pick a daily goal on the Account page (Casual 3, Regular 5,
  Serious 10 or Intense 20 learning actions a day; Regular to start) and watch it fill as a ring in
  the sidebar's "Your progress" box. A learning action is a quiz question right on the first try, a
  missed question right on retry, a checkpoint question right, a flashcard review, or a Quick check
  right on the first try. Every 7 days
  in a row of your streak earns a streak freeze (hold up to 2); miss a day and one is used for you,
  so the streak keeps going. Days end at midnight UTC (signed-in users)
- Review what you missed: Your videos → Review lists the quiz questions you got wrong on your first
  try, grouped by topic. "Due now" shows the ones the feed would ask now, "All" the rest too, each
  saying when it comes back ("tomorrow", "in 3 days"). Retry any of them (retries don't change your
  points); get one right and it's cleared from the list
- Review cards in the feed: after the 6th video of every 10, a signed-in user with a missed
  question that's due gets it back as a Review card. Right clears it; wrong shows the answer and
  brings it back after 1 day, then 3, then every 7 (the Review tab uses the same schedule)
- Topic mastery: a level from 1 to 5 in each topic you learn in. Your first right quiz answer in a
  topic is level 1; enough right answers across enough of its videos unlock a checkpoint, 5
  questions from videos you've watched there (your misses first). Get 4 right to go up a level; a
  fail means an hour's wait. Topics you haven't practised in 3 weeks are marked "Needs practice"
  (the level stays). See your levels by subject on Your videos → Mastery (also in the Profile menu
  and sidebar), and a "Checkpoint ready" card shows up in the feed when one unlocks. Checkpoints
  don't change your points (signed-in users)
- Placements ("Already know a topic?"): in a topic you follow where you're at level 0 or 1, take a
  5-question placement drawn from any of its videos' quizzes. Get 4 right to go straight to level
  2. One try a day per topic; it never changes your points (signed-in users)
- Mastery shapes your feed: a few videos from topics that need practice or are close to their next
  checkpoint come up sooner (at most about 1 card in 4), with a small chip saying why
  ("Practice: Algebra 2", "Toward level 3"). Guests get the plain shuffle
- Flashcards in the feed: every few videos, a Flashcards card with a few random cards about your
  topics, written by the same local AI in the background from the Quick reads (Wikipedia,
  Wikibooks, Wikiversity, arXiv and OpenAlex) and credited to their source, with the reading's
  picture when it has one. Flip them with a click, Space or
  Enter. Signed-in users mark a flipped card "Got it" or "Still learning" right in the feed, which
  puts it in My flashcards, and study them later on Your videos →
  Flashcards (also in the Profile menu and sidebar) with Leitner boxes: "Got it" moves a card up a
  box and it comes back after 1, 2, 4, 8 or 16 days, "Still learning" sends it back to box 1.
  Guests can flip cards but not mark them
- Quick checks in the feed: after every 7th video of 10, one multiple-choice question about your
  topics, written by the same local AI in the background from a Quick read and credited to it. Pick
  an answer and the server says which was right and why. Practice only: no points or leaderboard
  place. Signed-in users don't see a question again for 30 days, and a right first answer counts
  toward the daily goal once. Guests can answer too
- Add any topic: type one to three words ("black holes", "guitar") and press Enter. You get the
  topic we have, or a new one made on the spot, in about a second; an AI checks new ones afterwards,
  and only you see yours until it has (signed-in users; guests can pick topics we already have)
- Learning progress: mark each Study notebook video planned, in progress or completed, see your
  totals, get completed videos back for review after 7 days, and download the plan as a CSV
  (Your videos → Learning progress)
- Admin page: ban users, blacklist videos, approve or remove topics users added, rewrite or dismiss reported
  quizzes, refresh or hide a topic's Quick read from any source, hide just a Quick read's Commons picture (that file stays off
  every card until allowed again), have a bad flashcard set or Quick check set written again, see a log of every admin action, and read the
  security log (logins, failed logins, blocked requests). One tab per area, with a "needs
  attention" summary on top and search and filters on every list
- Account page (Profile menu → Account): see your sign-in details, set your daily goal, choose whether you show on the
  leaderboard, change your username or password, turn on two-step verification, and delete your
  account and everything in it for good (asks for your password again, plus a code if two-step
  verification is on)
- Two-step verification: turn it on from the Account page with an authenticator app (Google
  Authenticator, Microsoft Authenticator and the like), and logging in asks for a 6-digit code from
  the app after your password. You get 10 one-time recovery codes in case you lose your phone.
  Admins must have it on to use the admin page

## Stack (subject to change)

- **Backend:** Java 25, using Javalin 7, built with Maven, tested with JUnit
- **Frontend:** React 19 + TypeScript, built with Vite (Node 24), styled with Tailwind CSS 4 and shadcn/ui components, tested with Vitest
- **Database:** PostgreSQL 18. The schema is one Flyway file, `backend/src/main/resources/db/migration/R__schema.sql`
- **Local development:** Docker Compose runs all of the above, so the only tools you need are Docker Desktop and Git
- **External services:** YouTube Data API; for Quick reads, the official APIs of Wikipedia,
  Wikibooks and Wikiversity (MediaWiki `api.php`), arXiv (`export.arxiv.org/api/query`) and
  OpenAlex (`api.openalex.org/works`). None needs a key; OpenAlex takes an optional free one
  (`OPENALEX_API_KEY`) for a bigger daily budget. Quick read pictures are loaded by the browser
  from Wikimedia Commons (`upload.wikimedia.org`)
- **LLM:** [Ollama](https://ollama.com) running the free, open `gemma4:e4b` model (Apache 2.0) in its
  own container, for video summaries and quizzes. It runs on your CPU, so there's no API key and no bill

```
Browser ──▶ React frontend (localhost:5173) ──/api──▶ Javalin backend (localhost:7070) ──▶ PostgreSQL (localhost:5432)
                                                              └──────▶ Ollama (no port, Docker only)
```

The frontend never talks to the database or the LLM. Postgres only accepts connections from your own
machine, and only the backend has its password. Docker enforces this too: the database and backend
share one network (`data`), the backend and frontend share another (`web`), and the backend and
Ollama share a third (`llm`), so the frontend container can't reach the database or Ollama. Keep new
frontend code going through `/api`.

## Project layout

```
backend/                      Java backend (Maven project; Dockerfile builds and runs it)
  src/main/java/edu/cpsc488/brainfeed/   App.java plus one package per area (auth, feed, study, topics, ...)
  src/main/resources/db/migration/       R__schema.sql: the schema.sql / seed script (tables + seeded topics), the only one
  src/test/java/                         JUnit tests, in the same package as the class they test
frontend/                     React app (Vite project)
  src/pages/                    one component per screen (LoginPage, FeedPage, YourVideosPage, ...)
  src/components/               the pieces pages are built from; layout/ templates and ui/ (shadcn/ui)
  src/api/                      typed calls to the backend, all through request() in api/client.ts
  src/lib/                      small helpers: dates, progress numbers, theme, notebook search
  src/styles/, src/assets/      color theme and fonts; images (the logo)
  src/**/*.test.ts(x)           Vitest tests, next to the file they test
docs/                         developer guides (see "Docs" below)
docker-compose.yml            runs the whole app locally: database, backend, frontend, LLM
.env.example                  template for your local settings and secrets
SECURITY.md                   security requirements. Read before touching auth code
pgadmin/servers.json          sets up the optional database GUI (see "Looking at the database")
.github/                      CI workflow and Dependabot settings
```

What each backend package owns, and how a request moves through them, is in
[docs/architecture.md](docs/architecture.md).

## Docs

| Doc | What's in it |
|---|---|
| [docs/architecture.md](docs/architecture.md) | Layers, Docker networks, backend packages, the path of a request, background jobs |
| [docs/api.md](docs/api.md) | Every endpoint with its request and response shapes |
| [docs/database.md](docs/database.md) | Every table, migrations, looking at the data, test databases |
| [docs/testing.md](docs/testing.md) | Writing and running tests, what CI checks |
| [docs/frontend.md](docs/frontend.md) | How each screen behaves, adding a page or component |
| [docs/ai-features.md](docs/ai-features.md) | The local LLM: summaries, quizzes, topic review, prompt safety |
| [docs/adding-a-feature.md](docs/adding-a-feature.md) | A checklist for building a feature end to end |
| [SECURITY.md](SECURITY.md) | Security requirements, how each is met, known gaps |

## Running locally

Everything runs in Docker, so the only things you install are **Docker Desktop** and **Git**. Java,
Maven, Node and PostgreSQL run inside containers at versions pinned in `docker-compose.yml` and
`backend/Dockerfile`, so every laptop runs exactly the same setup. Library versions are pinned in
`backend/pom.xml` (Java) and `frontend/package.json` + `package-lock.json` (JavaScript).

Commands below are for **PowerShell** on Windows. Open it from the Start menu, or use the terminal
in VS Code or IntelliJ. The `docker` and `git` commands work the same in Git Bash; the PowerShell-only
lines are `Copy-Item` (use `cp`) and the secret generator (use `openssl rand -base64 32`).

### 1. One-time setup

**Install Docker Desktop and Git:**

```powershell
winget install -e --id Docker.DockerDesktop
winget install -e --id Git.Git
```

**Install WSL 2**, which Docker Desktop needs to run Linux containers. Open PowerShell **as
Administrator** (Start menu → type "PowerShell" → right-click → *Run as administrator*) and run:

```powershell
wsl --install --no-distribution
```

(If it says WSL is already installed, run `wsl --update` instead.)

Then **restart your laptop**. After the restart, open **Docker Desktop** from the Start menu, accept
the terms, and wait until it shows the engine is running. Docker Desktop must be running whenever
you work on the project. To check, run `docker version` in a new PowerShell window. It should
show both a **Client** and a **Server** section.

#### Create your .env file

Get the code and copy the settings template:

```powershell
git clone https://github.com/Brandon-Allshouse/CPSC488.git
cd CPSC488
Copy-Item .env.example .env
```

`.env` holds your local passwords and secrets. It's gitignored, so it never gets committed.
Three of its values must be filled in, and the app won't start without them. Run this line
**three times**, to get three different random values:

```powershell
$b = New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [Convert]::ToBase64String($b)
```

Open the file with `notepad .env`. Paste the first value after `DB_PASSWORD=`, the second after
`PASSWORD_PEPPER=` and the third after `MFA_ENCRYPTION_KEY=` (no spaces or quotes), then save.
Everyone generates their own values; don't share your `.env`. If your `.env` is older than
two-step verification, add a `MFA_ENCRYPTION_KEY=` line with a new value the same way.

### 2. Start the app

From the `CPSC488` folder:

```powershell
docker compose up --build
```

The first run downloads everything and takes several minutes; later runs take seconds. The logs of
every part (`db-1`, `backend-1`, `frontend-1`, `ollama-1`, ...) appear in this window. When the
frontend prints `Local: http://localhost:5173/`, open **http://localhost:5173** in your browser.

The first run also downloads the AI model for video summaries (about 6.6 GB, once). The app works
while that happens; summaries just say the writer isn't running until `ollama-pull-1` prints
`success` and exits. It needs about 4 GB of free RAM while it's writing (see "Video summaries and
quizzes" below).

New passwords must be at least 15 characters; a few random words works well.

To stop, press `Ctrl+C` in that window. Your database is kept for next time.

### 3. Day-to-day development

| You changed... | What to do |
|---|---|
| Frontend code (`frontend/src`) | Nothing. Save the file and the browser updates. |
| Backend code (`backend/src`) | `Ctrl+C`, then `docker compose up --build` again. Only the backend rebuilds, usually in under a minute. |
| Database schema | Edit `backend/src/main/resources/db/migration/R__schema.sql` (never add a new file), then restart as for backend code. Every statement must be safe to run twice (see "Database migrations" below). |
| Java library needed | Add it to `backend/pom.xml`, then restart as for backend code. |
| npm package needed | With the app running: `docker compose exec frontend npm install <package>`. This updates `package.json` and `package-lock.json`; commit both. Don't run `npm install` directly on Windows while using Docker. |
| `.env` values | `Ctrl+C`, then `docker compose up` again. |

Other useful commands:

```powershell
docker compose up --build -d         # start in the background instead
docker compose logs -f backend       # follow one part's logs (backend, frontend or db)
docker compose down                  # stop and remove the containers (data is kept)
docker compose down -v               # ERASES the local database, the AI model and cached packages
```

### Database migrations

The whole schema and the seeded topics are in one file,
`backend/src/main/resources/db/migration/R__schema.sql`, and it stays the only one. To change the
schema, edit that file. Flyway runs it again on backend startup whenever it changes, on new and
existing databases, so nobody has to reset anything and data is kept. Because it re-runs, every
statement has to be safe to run twice (`CREATE TABLE IF NOT EXISTS`, `ADD COLUMN IF NOT EXISTS`,
seeds with `ON CONFLICT DO NOTHING`); the file's header and
[docs/database.md](docs/database.md#migrations) show how, and `SchemaTest` checks it.

Databases made with the old versioned files (`V1__...` and so on, before 2026-11-28) catch up on
their own the next time the backend starts. If you run the backend from an IDE, delete
`backend/target` once (or run `mvn clean`), so an old copy of a deleted file isn't picked up.

### Tests and checks

```powershell
docker compose run --rm backend-tests                                   # backend tests (starts the database if needed)
docker compose run --rm backend-tests mvn -B verify -P security-scan    # scan Java libraries for known vulnerabilities (slow the first time)
docker compose exec frontend npm test                                   # frontend unit tests (app must be running)
docker compose exec frontend npm test -- src/pages/FeedPage.test.tsx   # run one frontend test file
docker compose exec frontend npm run build                              # TypeScript type-check + production build (app must be running)
docker compose exec frontend npm run audit:security                     # scan npm packages for known vulnerabilities (app must be running)
```

Run frontend tests with Vitest, not `node` directly: Node does not execute `.ts` or `.tsx` test files.

The security scan needs a free `NVD_API_KEY` in `.env` (see `.env.example`). The first run downloads
the vulnerability database, which takes a while; later runs reuse it. GitHub Actions also runs it
every week once the key is saved as the `NVD_API_KEY` repository secret (how to add it:
[docs/testing.md](docs/testing.md#the-weekly-vulnerability-scan)).

**Writing tests.** Every new class or component should come with tests. The three kinds of
backend tests (unit, database, API), frontend tests, running one test or two runs at once, and
what CI runs are in [docs/testing.md](docs/testing.md). When you add an `/api/me` or `/api/admin`
route, add it to the lists in `AccessControlTest`. Use plain test data like `test@sru.edu` and
`testuser`.

CI (`.github/workflows/ci.yml`) runs the tests, `npm audit`, the build, a Docker build, and CodeQL
on every push to `main` and every pull request.

### Dependency updates

Every week, Dependabot opens one PR for each kind of dependency (npm, Maven, Docker, GitHub
Actions) with everything that has a new version at least 14 days old. CI runs on each one. If CI
passes, it's normally safe to merge. If it fails, the update needs a code change first, so don't
merge it as is.

The exception is Java, Node and Postgres. Dependabot is set up not to suggest new major versions
of these (see `.github/dependabot.yml`), because each one is set in several files that all have
to change together. Docker images are pinned to a digest as well as a tag
(`postgres:18@sha256:...`), so every laptop runs the exact same build; when a tag gets a new build
with security patches, Dependabot's Docker PR updates the digest, and the next
`docker compose up --build` after you pull it downloads the new one. The Maven images
(`maven:3.9.15-eclipse-temurin-25`) are the exception: Dependabot skips them, so they have no
digest, and your laptop keeps the copy it downloaded first. Run this every so often to refresh
them:

```powershell
docker compose pull backend-tests; docker compose build --pull backend
```

When it's time to move to a new version, change everything in one row in a single PR:

| Upgrading | What to change |
|---|---|
| Java | `maven.compiler.release` in `backend/pom.xml`, all three `FROM` lines in `backend/Dockerfile` (the run image's digest too), the `backend-tests` image in `docker-compose.yml`, both `java-version` lines in `.github/workflows/ci.yml`, and the Stack section above. Also update the Maven version in those `maven:` tags to the newest one. |
| Node | Both `node:` images (`frontend-init` and `frontend`, tag and digest) in `docker-compose.yml`, `node-version` in `ci.yml`, and `@types/node` in `frontend/package.json` (to the same major version as Node). |
| Postgres | The `db` image (tag and digest) in `docker-compose.yml` and the `postgres` service in `ci.yml`, and rename its volume as the comment there explains. Everyone's local database will start empty. |

To find the digest for a new tag, run `docker buildx imagetools inspect postgres:19` and copy the
`Digest:` line.

Only upgrade to long-term support (LTS) versions: Java 21, 25, 29 and so on (one every two years),
and even-numbered Node versions. The versions in between only get about six months of updates.

### Troubleshooting

| Problem | Fix |
|---|---|
| `docker` "is not recognized" | Restart your laptop after installing Docker Desktop. |
| `failed to connect to the docker API at npipe:////./pipe/docker_engine`, `error during connect`, or `cannot find the file specified` | Docker Desktop isn't running. Start it from the Start menu and wait for the engine. If it won't start, make sure WSL is installed (step 1). |
| `The Windows Subsystem for Linux is not installed` | Run `wsl --install --no-distribution` in an Administrator PowerShell, then restart the laptop. |
| Docker Desktop: "WSL 2 installation is incomplete" or "WSL needs updating" | Run `wsl --update` in PowerShell, then restart Docker Desktop. |
| Docker Desktop: "Virtualization support not detected" | Virtualization is turned off in your laptop's BIOS/UEFI settings. Search your laptop model + "enable virtualization". |
| `env file ...\.env not found` or `Set DB_PASSWORD in .env` | `.env` is missing or misnamed. It must be in the `CPSC488` folder and named exactly `.env`. Check with `Get-ChildItem -Force .env`; Notepad sometimes saves it as `.env.txt`. |
| Node reports `Unknown file extension ".tsx"` when you run a frontend test | Don't launch the test file with `node`. Run it through Vitest instead: `docker compose exec frontend npm test -- src/pages/FeedPage.test.tsx` (the app must be running). |
| `Cross-site request blocked.` when logging in or signing up | The address in your browser isn't in `ALLOWED_ORIGINS` (in `.env`). Open exactly **http://localhost:5173**; `127.0.0.1:5173` counts as a different site. To see what was blocked, run `docker compose logs backend` and look for `event=cross_site_write`. If you really need another address, add it to `ALLOWED_ORIGINS` (comma-separated) and run `docker compose up -d backend`. |
| pgAdmin: `failed to resolve host 'db'` (or the backend can't reach `db`) after pulling | Your containers are still on the old shared network from before the database got its own. Run `docker compose up -d` (and `docker compose --profile tools up -d pgadmin` if you use pgAdmin) to recreate them on the new networks. Your data and pgAdmin settings are kept. |
| Backend: `DB_PASSWORD is not set`, `PASSWORD_PEPPER ...` or `MFA_ENCRYPTION_KEY ...` | That value in `.env` is blank or invalid (the MFA key must be exactly 32 bytes, base64). Generate one as in step 1. Never change `MFA_ENCRYPTION_KEY` once accounts use two-step verification, or their codes stop working. |
| Backend: `password authentication failed for user "..."` | `DB_PASSWORD` changed after the database was created. Reset the local database: `docker compose down -v`, then `docker compose up --build`. This erases local data. |
| Database starts empty after pulling the PostgreSQL 18 upgrade | Expected: Postgres can't read data files from an older major version, so the database moved to a new volume and starts fresh. Sign up again. To free the old volume's disk space: `docker volume rm brainfeed_brainfeed-data`. |
| Backend: Flyway error while running `R__schema.sql` (e.g. `relation ... already exists`) | A statement in the schema file isn't safe to run twice. Fix it as in [docs/database.md](docs/database.md#migrations) (`IF NOT EXISTS`, `ON CONFLICT DO NOTHING`); `docker compose run --rm backend-tests` catches this before you push. |
| `port is already allocated` (5432, 7070 or 5173) | Something else is using that port. For 5432 it's usually a separately installed PostgreSQL: stop it in the Services app (`postgresql-x64-…`). For 7070/5173, close any backend or `npm run dev` you started outside Docker. |
| Login page shows `Request failed (500)`, and frontend logs show `ECONNREFUSED` | The backend isn't running or crashed. Look for the error in the `backend-1` lines, or run `docker compose logs backend`. |
| The page says `Couldn't reach BrainFeed. Check your connection and try again.` | The browser got no answer at all, so the frontend container itself is down (or you're offline). Run `docker compose up` and refresh. |
| Frontend edits don't show up | Wait a second (changes are detected by polling), then refresh. If still stuck, `Ctrl+C` and `docker compose up`. |
| Frontend: `EACCES: permission denied` (in `node_modules` or `dist`) | The frontend runs as the unprivileged `node` user, and those files were written by an older container running as root. `docker compose up` fixes it on its own (the `frontend-init` step hands them over); for a `docker compose run --no-deps frontend ...`, run `docker compose run --rm frontend-init` once first. |
| `Too many failed login attempts` while testing | 10 wrong passwords in 15 minutes blocks your IP (see `LoginThrottle`). The limits are kept in memory, so run `docker compose restart backend`. |
| Video Summary says "The summary writer isn't running right now" | Right after the first `docker compose up`, the model is still downloading: wait for `ollama-pull-1` to print `success`. Otherwise run `docker compose logs ollama ollama-pull` and `docker compose logs backend` (look for `Study material paused`). If the model is missing, `docker compose up -d ollama-pull` downloads it again. |
| New topics stay under "Explore" | The AI review moves them to a better subject, so Ollama is down or the model is still downloading (same fix as the row above). Waiting topics are reviewed the next time the backend starts. Adding topics still works without it. |
| `docker compose run --rm backend-tests` fails with `Couldn't create the test database` | The database tests need the `db` service. Run `docker compose up -d db` and try again. If `DB_PASSWORD` changed since the database was created, see the `password authentication failed` row. |
| Summaries are very slow, or Docker runs out of memory | The model runs on the CPU and needs about 4 GB of free RAM. Close other heavy apps, and in Docker Desktop → Settings → Resources give it at least 8 GB. The first summary after 30 idle minutes is slower because the model has to load again. |
| Sign-up hangs a few seconds with no internet | The breached-password check is timing out. Set `PASSWORD_BREACH_CHECK=false` in `.env` while offline, and restart. |
| http://localhost:5050 (pgAdmin) won't load | pgAdmin doesn't start with a plain `docker compose up`. Run `docker compose --profile tools up -d pgadmin` and wait about 20 seconds. If it still won't load, `docker compose logs pgadmin` says why (usually `PGADMIN_PASSWORD` is blank in `.env`). |

### Optional: running without Docker (for IDE debugging)

Docker is the standard way to run the project. Running the backend or frontend directly on Windows
is only worth it if you want breakpoints in IntelliJ or VS Code. The database still runs in Docker.

1. Install the tools. Maven isn't available through winget, so the script downloads it into
   `C:\Users\<you>\tools` and adds it to your PATH. Afterwards, close and reopen PowerShell.

   ```powershell
   winget install -e --id EclipseAdoptium.Temurin.25.JDK
   winget install -e --id OpenJS.NodeJS.LTS

   $v = '3.9.15'; $dest = "$env:USERPROFILE\tools"
   New-Item -ItemType Directory -Force $dest | Out-Null
   $ProgressPreference = 'SilentlyContinue'
   Invoke-WebRequest "https://archive.apache.org/dist/maven/maven-3/$v/binaries/apache-maven-$v-bin.zip" -OutFile "$dest\maven.zip" -UseBasicParsing
   Expand-Archive "$dest\maven.zip" -DestinationPath $dest -Force
   Remove-Item "$dest\maven.zip"
   $userPath = [Environment]::GetEnvironmentVariable('Path', 'User')
   [Environment]::SetEnvironmentVariable('Path', "$userPath;$dest\apache-maven-$v\bin", 'User')
   ```

2. Stop the Docker backend and frontend if they're running (`docker compose down`), then start only
   the database: `docker compose up -d db`.
3. Backend: `cd backend; mvn compile exec:java`, or in IntelliJ open the `backend` folder as a Maven
   project and run `App.main`. It reads `.env` from the repo root automatically.
4. Frontend, in a second window: `cd frontend; npm install; npm run dev`.

Common native-setup problems:
- `npm.ps1 cannot be loaded because running scripts is disabled`: run
  `Set-ExecutionPolicy -Scope CurrentUser RemoteSigned` once, then reopen PowerShell.
- Maven says `JAVA_HOME` is not defined correctly: run
  `[Environment]::SetEnvironmentVariable('JAVA_HOME', (Split-Path (Split-Path (Get-Command java).Source)), 'User')`,
  then reopen PowerShell.

## Frontend

The UI is React with [shadcn/ui](https://ui.shadcn.com) components styled with
[Tailwind CSS](https://tailwindcss.com). How each screen behaves, the styling rules, adding a
shadcn/ui component and the course requirements checklist are in
[docs/frontend.md](docs/frontend.md).

### Adding a page

Every signed-in page uses `PageLayout`, and `FeedPage.tsx` switches between pages with its `view`
state. The steps, with an example, are in [docs/frontend.md](docs/frontend.md#adding-a-page).

## Contributing

Nobody commits directly to `main`. Every change goes on its own short-lived branch, made from an
up-to-date `main`, and gets merged back through a pull request.

### 1. Pull before you start

Always start from the latest `main`, so you're building on everyone else's work and not an old
copy of it:

```powershell
git switch main
git pull
docker compose up --build
```

Rebuilding after a pull picks up schema and dependency changes.

### 2. Make a branch for your change

Create one branch per feature or fix, named after what it does:

```powershell
git switch -c feature/interest-selection
```

Start the name with `feature/` for new functionality or `fix/` for bug fixes, followed by a few
words separated by hyphens (`feature/video-feed`, `fix/login-error-message`). Keep each branch
focused on one thing. Small branches are easier to review and cause fewer merge conflicts.

### 3. Commit and push

```powershell
git add <files>
git commit -m "Add interest selection page"
git push -u origin feature/interest-selection
```

Never commit `.env`. It's gitignored, but check `git status` before committing anyway.

### 4. Keep your branch up to date

If `main` changes while you're working, bring those changes into your branch before opening a pull
request, and again if it falls behind while waiting for review:

```powershell
git switch main
git pull
git switch feature/interest-selection
git merge main
```

If Git reports merge conflicts, fix the marked sections in each file, then `git add` them and
`git commit`. Ask the teammate who wrote the other change if you're unsure which version to keep.

### 5. Open a pull request

Open a pull request into `main` on GitHub. Before merging:

- CI must pass (tests, `npm audit`, build and CodeQL; see [docs/testing.md](docs/testing.md#what-ci-runs)).
- A teammate should review it. If it touches accounts, sessions, user input or the database, check
  it against [SECURITY.md](SECURITY.md).

After it's merged, delete the branch on GitHub, and locally:

```powershell
git switch main
git pull
git branch -d feature/interest-selection
```

Then start your next change from step 1.

## Configuration

Settings are read from `.env` in the repo root, and real environment variables override it.
Every setting is described in [`.env.example`](.env.example): `DB_USER`, `DB_PASSWORD`, `DB_URL`, `DB_POOL_SIZE`,
`PASSWORD_PEPPER`, `MFA_ENCRYPTION_KEY`, `PASSWORD_BREACH_CHECK`, `COOKIE_SECURE`, `ALLOWED_ORIGINS`, `TRUSTED_PROXIES`, `PORT`, `SECURITY_LOG_FILE`, `SECURITY_LOG_MAX_MB`,
`YOUTUBE_API_KEY`, `OLLAMA_URL`, `OLLAMA_MODEL`, `WIKIPEDIA_CONTACT`, `WIKIPEDIA_READINGS`, `READING_SOURCES`, `OPENALEX_API_KEY`, `NVD_API_KEY`, `PGADMIN_EMAIL`, `PGADMIN_PASSWORD`.
Inside Docker, `docker-compose.yml` overrides `DB_URL`, `TRUSTED_PROXIES` and `OLLAMA_URL` for you.
The test runner also reads an optional `TEST_DB_NAME` (see [docs/testing.md](docs/testing.md)).

**Users' IP addresses.** Browsers reach the backend through a proxy (Vite in development), so the
backend learns each user's real IP from the proxy's `X-Forwarded-For` header, and only believes
that header from the proxies listed in `TRUSTED_PROXIES` (see `ClientIp.java`). Docker Compose
sets it to the frontend container. In local Docker everyone shows up as the same address, your
own machine as Docker sees it (something like `172.x.0.1`). In production, set `TRUSTED_PROXIES`
to the web server in front of the backend, and make sure that server sets `X-Forwarded-For`.

### Getting a YouTube API key

The feed shows videos fetched from YouTube. Without a key the app still runs, but the feed stays
empty. Each person gets their own free key:

1. Go to https://console.cloud.google.com, sign in, and create a project (any name).
2. Open **APIs & Services → Library**, search for **YouTube Data API v3**, and click **Enable**.
3. Open **APIs & Services → Credentials → Create credentials → API key**. Copy the key.
4. Click the new key, and under **API restrictions** choose **Restrict key → YouTube Data API v3**,
   then save. That way a leaked key can't be used for any other Google service.
5. Paste it after `YOUTUBE_API_KEY=` in `.env`, then `Ctrl+C` and `docker compose up` again.

Within a minute of starting, the backend logs `Fetched N videos for topic ...`. The free quota is
10,000 units a day and each topic search costs 100, so the backend searches new topics as soon as
someone needs them and refreshes the rest slowly, within a budget of 80 searches a day. If the
budget is used up, the feed says there are no videos yet, and they get fetched the next day. How
it decides is in [docs/architecture.md](docs/architecture.md#youtube-quota).

### Video summaries and quizzes

Summaries, quizzes and the review of typed topics use a free, open model (`gemma4:e4b` by default)
running in the `ollama` container on your own CPU, so there's no API key. `docker compose up`
starts it, and `ollama-pull` downloads the model the first time (about 6.6 GB). It needs about 4
GB of free RAM while writing.

To use another model, set `OLLAMA_MODEL` in `.env`, then run `docker compose up -d ollama-pull`
and `docker compose up -d backend`. The queue and its limits, the prompts, the speed measurements
and how we picked the model are in [docs/ai-features.md](docs/ai-features.md).

### Looking at the database

The `db` service has to be running (the app, or just `docker compose up -d db`).

```powershell
docker compose exec db sh -c 'psql -U $POSTGRES_USER -d brainfeed'   # SQL prompt: \dt lists tables, \q quits
docker compose --profile tools up -d pgadmin                          # pgAdmin at http://localhost:5050
```

pgAdmin needs a `PGADMIN_PASSWORD` in `.env` first. Logging in, the psql quoting tip for
PowerShell and some useful queries are in
[docs/database.md](docs/database.md#looking-at-the-database).

## API

The full reference, with request and response shapes and error codes, is in
[docs/api.md](docs/api.md). Writes must be JSON, `/api/me` routes need a login, and `/api/admin`
routes need an admin with two-step verification on. By area:

### Auth API

Sign up, log in (with the two-step code step), log out and the current user, under `/api/auth`, plus
deleting the account, changing its password or username, and two-step verification under
`/api/me`. With two-step verification on, deleting the account and changing the password also need
a code, and turning it on signs out every other device. See
[docs/api.md](docs/api.md#auth-api).

### Feed API

Topics, interests, thumbs up/down and the feed: `/api/topics`, `/api/me/interests`,
`/api/me/video-feedback`, `/api/feed`, and Quick reads at `/api/readings`. See [docs/api.md](docs/api.md#feed-api).

### Watch history API

`/api/me/watch-history`, the newest 25 plays. See [docs/api.md](docs/api.md#watch-history-api).

### Playlists API

`/api/me/playlists`, including Watch later. See [docs/api.md](docs/api.md#playlists-api).

### Study notebook API

`/api/me/saved-videos`, `/api/me/study-notes` and `/api/me/learning-progress`. See
[docs/api.md](docs/api.md#study-notebook-api).

### Study API

A video's summary and quiz, reporting a wrong one, and the leaderboard:
`/api/videos/{youtubeId}/study`, `/api/me/quiz-reports/{youtubeId}`, `/api/leaderboard` and
`/api/me/leaderboard-visibility`. See [docs/api.md](docs/api.md#study-api).

### How scoring works

Answers are checked on the server, and only a signed-in user's first answer to each question
counts: 10 points if it's right, plus a daily streak (days in a row, UTC, with at least one right
first answer). Every 7 days of streak earns a streak freeze, up to 2; a missed day uses one
automatically so the streak goes on, and the leaderboard shows a streak a freeze will save instead
of 0. The daily goal doesn't change points or the leaderboard. The full rules are in
[docs/api.md](docs/api.md#how-scoring-works).

### Daily goal API

`GET /api/me/goal` (your goal, today's learning actions, streak and freezes) and `PUT /api/me/goal`
(`{ "dailyGoal": 3 | 5 | 10 | 20 }`). What counts as a learning action is listed in
[docs/api.md](docs/api.md#daily-goal-api).

### Missed questions API

The Review tab: `/api/me/missed-questions` lists the questions you got wrong the first time, and a
right retry clears one (retries never score). `/api/me/review/due` gives the feed's Review cards
the few that are due now. See [docs/api.md](docs/api.md#missed-questions-api).

### Topic mastery API

Levels per topic and checkpoints: `/api/me/mastery`, plus starting a checkpoint or a placement and
answering it (answers never score). See [docs/api.md](docs/api.md#topic-mastery-api).

### Flashcards API

The feed's cards (`/api/flashcards?topics=`, public) and each user's deck and reviews
(`/api/me/flashcards`).
See [docs/api.md](docs/api.md#flashcards-api).

### Quick checks API

The feed's practice questions (`/api/quick-checks?topics=`, public, never with answers) and the
answer check (`POST /api/quick-checks/{id}/answer`).
See [docs/api.md](docs/api.md#quick-checks-api).

### Topic finder API

`POST /api/me/topics`, the "Type a topic" box. See [docs/api.md](docs/api.md#topic-finder-api).

### Admin API

Everything under `/api/admin`. See [docs/api.md](docs/api.md#admin-api).

## Test logins

With the app running, create a test user and a test admin with one command from the repo root:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\create-test-accounts.ps1   # or, in Git Bash: sh scripts/create-test-accounts.sh
```

| Role | Email | Username | Password |
|---|---|---|---|
| User | `test@sru.edu` | `testuser` | `quiet lemon river walk` |
| Admin | `admin@sru.edu` | `testadmin` | `brave otter sings loudly` |

Admins need two-step verification for the admin page, so the first time you sign in as
`testadmin`, open **Account** and turn it on with an authenticator app on your phone (Google
Authenticator, Microsoft Authenticator and the like all work). Save the recovery codes it shows.

These are for your own laptop only: the passwords are public, so never create them on a server
anyone else can reach. There are no built-in accounts, on purpose (SECURITY.md, "Default credentials").

## Database script

**Looking for `schema.sql`?** It's
[`backend/src/main/resources/db/migration/R__schema.sql`](backend/src/main/resources/db/migration/R__schema.sql):
the schema and the seed data in one plain SQL file. (The `R__` prefix is Flyway's naming for a
script it re-runs whenever the file changes.)

The whole schema plus the seeded subjects and topics is one script,
[`backend/src/main/resources/db/migration/R__schema.sql`](backend/src/main/resources/db/migration/R__schema.sql)
(25 tables, 138 topics: 23 subjects, 114 sub-subjects and Explore). It's the only schema file. The
backend runs it on startup (Flyway), so `docker compose up` is all you need for a working database.
Data lives in the `brainfeed-pgdata` Docker volume, so it survives restarts and rebuilds.

**Database configuration.** The only setting you have to fill in is `DB_PASSWORD` in `.env` (step 1
of "Running locally"). On its first start the `db` container creates the `brainfeed` database and
the `DB_USER` login (default `brainfeed`) with that password, and the backend connects with the
same two values; inside Docker, `docker-compose.yml` points `DB_URL` at the `db` service for you.
Postgres listens on `localhost:5432` only.

**Recreate the database from scratch** (erases every account and all local data):

```powershell
docker compose down
docker volume rm brainfeed_brainfeed-pgdata
docker compose up --build
```

Postgres starts with an empty `brainfeed` database and the backend runs the script into it.
`docker compose down -v` works too, but it also deletes the downloaded AI model (6.6 GB) and the
cached npm and Maven packages, so the next start is slow.

**Run it by hand with psql** (the `db` service must be running). This builds a fresh copy in a new
database, `brainfeed_copy`, without touching the app's own:

```powershell
docker compose exec -T db sh -c 'createdb -U $POSTGRES_USER brainfeed_copy'
Get-Content -Raw backend/src/main/resources/db/migration/R__schema.sql | docker compose exec -T db sh -c 'psql -1 -v ON_ERROR_STOP=1 -U $POSTGRES_USER -d brainfeed_copy'
```

In Git Bash, use `< backend/src/main/resources/db/migration/R__schema.sql` at the end of the second
command instead of `Get-Content ... |`. The script is safe to run again on a database that already
has its tables and data. Remove the copy with
`docker compose exec db sh -c 'dropdb -U $POSTGRES_USER brainfeed_copy'`.

## Libraries

Docker installs all of these; there's nothing to install by hand. Versions are pinned in
`backend/pom.xml` and `frontend/package.json` (exact installed versions in `package-lock.json`).

**Backend** (`backend/pom.xml`, Java 25):

| Library | Version | Used for |
|---|---|---|
| Javalin | 7.2.4 | Web server and routing |
| Jackson (`jackson-databind`, `jackson-datatype-jsr310`) | 2.22.4 | JSON |
| PostgreSQL JDBC driver | 42.7.14 | Talking to the database |
| HikariCP | 7.1.0 | Database connection pool |
| Flyway (`flyway-core`, `flyway-database-postgresql`) | 13.12.2 | Runs `R__schema.sql` on startup |
| Bouncy Castle (`bcprov-jdk18on`) | 1.87 | Argon2id password hashing |
| ZXing (`core`) | 3.5.4 | QR codes for two-step verification setup |
| SLF4J (`slf4j-simple`) | 2.0.20 | Logging |
| JUnit Jupiter | 6.1.3 | Tests |

**Frontend** (`frontend/package.json`, Node 24):

| Library | Version | Used for |
|---|---|---|
| React, React DOM | 19.3.0 | UI |
| TypeScript | 7.0.2 | Types |
| Vite, `@vitejs/plugin-react` | 8.3.5, 6.1.1 | Dev server and build |
| Tailwind CSS, `@tailwindcss/vite` | 4.3.3 | Styling |
| `class-variance-authority`, `clsx`, `tailwind-merge` | 0.7.1, 2.1.1, 3.7.0 | Helpers for the shadcn/ui components (copied into `src/components/ui`, not a package) |
| lucide-react | 1.52.0 | Icons |
| `@fontsource-variable/inter` | 5.3.0 | The Inter font, served locally |
| Vitest, jsdom, `@testing-library/react` | 5.0.3, 30.1.2, 16.3.3 | Tests |

**Services** (Docker images in `docker-compose.yml` and `backend/Dockerfile`): PostgreSQL 18,
Ollama 0.40.11 (runs `gemma4:e4b`), Maven 3.9.15 with Eclipse Temurin 25, and yt-dlp 2026.10.26
(reads video captions, see SECURITY.md gap 20).

**Quick read sources** (no library, called with Java's own HTTP client; all keyless, OpenAlex
optionally with a key):
Wikipedia, Wikibooks and Wikiversity through MediaWiki's `api.php` with TextExtracts (text CC BY-SA
4.0), arXiv's query API (abstracts CC0 1.0), and OpenAlex's works API (OpenAlex's data is CC0;
each abstract is under its own work's license, and only CC BY, CC BY-SA, CC0 and public-domain
works are used, credited to their authors). The Atom reply from arXiv is read with the JDK's own
XML parser, locked down against XXE.

**Credits for pictures:** the lead pictures on wiki Quick reads are files on
[Wikimedia Commons](https://commons.wikimedia.org), shown only when Commons lists them as CC BY,
CC BY-SA, CC0 or public domain. Each picture's caption names its author and license and links its
Commons page, which has the full details. The pictures stay on Wikimedia's servers; BrainFeed
only links them.

## Admin accounts

There's no button or endpoint that makes someone an admin, on purpose: that way a bug or a stolen
session can't be used to hand out admin access. To make an account an admin, sign it up normally,
then open psql (see "Looking at the database") and run:

```sql
UPDATE users SET is_admin = true WHERE username = 'testuser';
```

The change takes effect on that user's next request; reload the page and **Admin** appears in the
Profile menu. The admin tools only open once the account has two-step verification on (Account
page); until then the admin page says so and every `/api/admin` request is refused. Set it back to `false` the same way to remove access. An admin can't be banned, so
remove admin access first if you ever need to. Admins can delete their own account like anyone
else, except the last one: make someone else an admin first, so there's always someone who can
moderate. An admin who loses their phone signs in with a recovery code; one who loses both is
helped the same way as any user (SECURITY.md, gap 1).

## Security

Security requirements, the standards they come from (NIST SP 800-63B, NIST SSDF, OWASP ASVS/Top 10)
and known gaps are in [SECURITY.md](SECURITY.md). **Read it before changing anything related to
accounts, sessions, input handling or the database.** Its "Checklist for new features" is the short
version.

## Roadmap

This is a class project, so scope is going to move around as we go. Rough direction:

1. **Done:** accounts/guest mode, interest selection, YouTube feed
2. **Done:** subjects and sub-subjects (Math → Algebra 2) covering the major areas of learning
3. **Done:** saved thumbs up/down, used in the feed (disliked videos are hidden, disliked channels come up less; guests' votes stay in the browser)
4. **Done:** the first Duolingo piece: an LLM summary and quiz questions for each video, from a free
   model running locally in Ollama. **Done:** scoring (first answers saved and checked on the
   server, points, daily streaks) and the leaderboard. **Done:** reviewing missed questions
   (Your videos → Review). **Done:** flashcards in the feed, written in the background from Quick
   reads, with a personal deck and Leitner-box reviews (Your videos → Flashcards). **Done:**
   Quick check questions in the feed, written in the background from Quick reads
5. **Done:** learning material beyond YouTube: Quick reads from Wikipedia, Wikibooks, Wikiversity,
   arXiv and OpenAlex, each through its official API (see "Quick reads" in docs/architecture.md for
   why these five, and why OpenStax, Project Gutenberg, Open Library and NASA weren't used), with
   free pictures from Wikimedia Commons on the wiki cards.
   **Maybe next:** more open sources if one gets an official text API (OpenStax has none today)
6. **Done:** add any topic. Users type a topic and get it in about a second; the LLM then
   reviews it in the background (better subject and search, harmful ones removed), so any subject
   can be covered. The list seeded in `R__schema.sql` is now the starting catalog. **Maybe
   next:** deeper levels (Math → Algebra 2 → Quadratics), which would need a recursive feed query
7. **Maybe:** TikTok/Instagram as additional content sources, if time allows

Nothing above is locked in. It's just where things stand right now.

## Status

Accounts are in place: sign up, log in, log out, and guest mode, with the backend, database and
security baseline set up. Users (and guests) pick interests and get a scrolling feed of short
educational YouTube videos for those topics. The seeded catalog has 23 subjects and 114
sub-subjects (plus an Explore subject for typed topics), so users can pick all of Math or just
Algebra 2. Up/down buttons on the feed page scroll one video at a time.

Signed-in users can like and dislike videos, save them to playlists and a study notebook, track
their learning progress on notebook videos, and see their watch history. Each video's "Video
Summary" box has a short summary and a 5-question quiz, written from the video's captions or
description by a free model running in Ollama the first time someone asks for it. Answers are
checked on the server; signed-in users earn points and a daily streak and show up on the
leaderboard (or hide from it), and can report a wrong summary or quiz for an admin to rewrite.
Signed-in users can also type any topic on the interests page and get it in about a second, new
ones included; an AI reviews new topics afterwards and admins can remove them. The feed also
shows Quick reads from Wikipedia, Wikibooks, Wikiversity, arXiv and OpenAlex, the wiki ones with a
free picture from Wikimedia Commons when the page has one. Every few videos the
feed also shows a few AI-written flashcards about the picked topics, written in the background from
those Quick reads; signed-in users save them to their own deck and review it on a Leitner schedule.
Every 10 videos there's also a Quick check: one AI-written practice question from a Quick read,
checked on the server. Accounts can turn on two-step
verification with an authenticator app, and change their password or username.

Backend tests cover the logic, every repository's SQL against a real Postgres, and the auth, feed,
quiz, flashcard, topic, admin and security setup over real HTTP, plus a check that every private route refuses
guests and non-admins. Frontend tests cover every page, component and API
module, including what the user sees while things load, when lists are empty and when a request
fails (each failed call shows a readable message instead of breaking the page).
