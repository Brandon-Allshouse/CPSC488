# Code Version 4 presentation guide

A 5 to 10 minute walkthrough of BrainFeed against the Code Version 4 requirements. Times add up
to about 9 minutes; the "if short on time" notes bring it down to 5.

## Before you present

- Start the app: `docker compose up -d`, then open http://localhost:5173.
- Have the test logins ready: run `scripts\create-test-accounts.ps1` (README, "Test logins") to
  get `testuser` and the admin `testadmin`.
- Open one video's summary and quiz beforehand, so it's already saved. The first summary after a
  restart can take 20 to 40 seconds on a laptop CPU.
- Have an authenticator app on your phone, and turn on two-step verification for `testadmin`
  (Account page) before you present: the admin page only opens for admins who have it.
- Have your editor open on the repo, and a terminal in the repo folder.

## 1. What BrainFeed is (30 seconds)

- A learning feed for any subject: short educational YouTube videos for the topics you pick, plus
  AI summaries and quizzes, points, streaks, a leaderboard and Wikipedia "Quick reads".
- Three layers, each in its own Docker container: React frontend → Java (Javalin) backend →
  PostgreSQL. A local AI model (Ollama) writes the summaries and quizzes.
- The browser only talks to the backend, and only the backend talks to the database
  (docs/architecture.md).

## 2. Requirement 1: full database and persistence (1.5 minutes)

**Say:**
- **Live database:** PostgreSQL 18, connected from Java with JDBC through a HikariCP connection
  pool (`backend/src/main/java/edu/cpsc488/brainfeed/db/Database.java`).
- **Schema script:** `backend/src/main/resources/db/migration/R__schema.sql`. It is the single
  setup and seed script: every table, constraint and index, plus the seeded subjects and topics.
  It's safe to run more than once, and the backend runs it automatically on startup. 25 tables and
  138 seeded topics.
- **Recreating it:** the README's "Database script" section shows how to start from an empty
  database, or run the script by hand with `psql` into a fresh copy.
- **Persistence:** the data lives in a Docker volume, so it survives restarts and rebuilds.

**Show:**
- Scroll through `R__schema.sql`: tables, `CHECK` constraints, foreign keys with
  `ON DELETE CASCADE`, and the seed data.
- Persistence: like a video, run `docker compose restart backend db`, reload the page, and the
  like is still there.

**CRUD on the core entities** (show two or three live):

| Entity | Create | Read | Update | Delete |
|---|---|---|---|---|
| User account | Sign up | Account page | Change username or password | Delete account (asks for a two-step code if it's on) |
| Playlists | New playlist | Your videos | Add or remove videos | Delete playlist |
| Notebook and study notes | Save a video, write a note | Notebook | Edit the note | Remove |
| Interests | Pick topics | Feed | Change picks | Unpick |
| Thumbs up/down | Vote | Feed weighting | Change vote | Clear vote |
| Watch history | Play a video | History list | (none) | Remove one or clear all |
| Quiz reports | Report a quiz | Admin list | (none) | Dismiss or rewrite |

## 3. Requirement 2: backend logic, data structures and security (2 minutes)

**Modular functions:** 70 API routes in packages by feature: `auth`, `feed`, `study`, `progress`,
`review`, `reading`, `saved`, `history`, `learning`, `admin`, `export`, `topics`. That
is far past the 15-function minimum. The full list is in docs/api.md.

**Data structures and algorithms** (pick two to show):
- `auth/LoginRateLimiter.java`: a map of per-user and per-IP queues of timestamps (`ArrayDeque`)
  makes a sliding-window rate limit, with a cap on how many keys it keeps in memory.
- `study/StudyGenerator.java`: a `PriorityQueue` decides which AI summary is written next, so a
  video someone is watching goes before background prefetches.
- `feed/VideoRepository.java`: a weighted random shuffle (Efraimidis–Spirakis) shows channels you
  disliked less often, without hiding them completely.
- `topics/TopicMatcher.java`: typo-tolerant topic matching using edit distance, so "calculas"
  finds "Calculus" (digits must match, so "Algebra 3" never becomes "Algebra 2").

**File operations:**
- The admin page's "Download full log" writes the audit log to a CSV file and streams it
  (`export/CsvFile.java`, `export/AuditLogExport.java`). Cells that start with `=`, `+`, `-` or
  `@` are escaped so a spreadsheet can't run them as formulas.
- Learning progress can be exported to CSV too.
- Security events (logins, failed logins, bans) are written to a log file that rotates at 5 MB
  (`auth/SecurityLogFile.java`). Admins can read it on the admin page.

**Security and validation** (have SECURITY.md open as the reference):
- Every SQL query is a `PreparedStatement` with `?` placeholders, so SQL injection isn't possible.
- Requests are strictly validated: unknown JSON fields are refused, and lengths and formats are
  checked on the server, not just in the browser.
- Passwords are hashed with Argon2id plus a secret "pepper", and checked against known breached
  passwords.
- Sessions use a cookie the page's scripts can't read (HttpOnly, SameSite=Strict). Cross-site
  writes are blocked.
- Role-based access: `/api/me` routes need a login, and `/api/admin` routes need an admin who has
  two-step verification on. Refusals are written to the security log. `AccessControlTest` checks
  every route.
- Two-step verification: authenticator-app codes plus one-time recovery codes. Optional for
  students, required for admins. With it on, deleting the account or changing the password also
  needs a code, and turning it on signs out every other device.
- Rate limits on login, the feed and the AI features. Stored IP addresses are deleted after 90
  days.

## 4. Requirement 3: frontend wired end to end (2 minutes, live demo)

Walk through this in order. Every step reads from or writes to the database.

1. **Sign up and pick interests:** the feed loads real videos for those topics.
2. **Watch and quiz:** press "Summarize and quiz me", answer a question, then open the
   **Leaderboard** and your points are there.
3. **Save:** add the video to a playlist and to the notebook, write a note, then open
   **Your videos** to see them.
4. **Quick read:** a Wikipedia card shows up in the feed every few videos.
5. **Account:** change your username, and the header updates straight away. If you have time,
   turn on two-step verification by scanning the QR code, log out, and log back in with a code.
6. **Admin page (admin account):** search users, see reported quizzes and Quick reads, view the
   audit log and download it as CSV. An admin without two-step sees a note pointing to the Account
   page instead.

Point out the real-time formatted output as you go: tables, search results, badges, and the
loading, empty and error states ("Try again" buttons) instead of blank screens.

## 5. Requirement 4: testing, error handling and documentation (1.5 minutes)

**Testing:**
- 1,206 backend JUnit tests, run against a real PostgreSQL test database, and 791 frontend
  Vitest tests. All pass.
- GitHub Actions runs both on every push, and a weekly job scans the Java libraries for known
  vulnerabilities.
- Show a green CI run, or run the backend tests:
  `docker compose --profile test run --rm --no-deps backend-tests`.

**Error handling:**
- Expected problems (bad input, not logged in, too many requests) come back as a clear JSON
  message with the right status code (`ApiException`).
- Anything unexpected is logged on the server, and the user only sees "Something went wrong on our
  end": no crash and no stack trace.
- If the database goes down, requests get "We can't reach the database right now. Try again in a
  moment." (503) within 5 seconds instead of hanging, and the connection pool reconnects by itself
  when it's back. If it's down when the backend starts, the backend logs one plain line and Docker
  starts it again until the database is up (`restart: unless-stopped`).
- Bad data in the database doesn't stop the app either: the startup quiz cleanup skips a saved
  quiz it can't read, logs it, and checks the rest.
- The frontend shows a message and a way to retry ("Try again" on every list, including the admin
  page), never a blank page. If a page crashes or fails to download after an update, an error
  screen with a "Reload page" button shows instead of a white screen
  (`frontend/src/components/ErrorBoundary.tsx`).
- Bad input never crashes the server: empty, `null`, wrong-type and broken JSON bodies sent to every
  write route come back as a clear 400, 401, 404 or 409, never a 500.
- Optional demo: `docker compose stop db`, click around and the app shows the "can't reach the
  database" message without crashing, then `docker compose start db` and the next click works.
  (Rehearsed 2026-12-01: 503 after 5 s, back to normal as soon as the database was healthy.)

**Documentation:**
- `README.md`: setup, database configuration, the "Database script" (including how to recreate the
  database), "Libraries" (exact versions) and "Test logins" sections (with the one-command script).
- `docs/`: the API reference, database, architecture, frontend, AI features and testing.
- `SECURITY.md`: every security control, mapped to NIST and OWASP, plus known gaps.
- Code comments: every class (tests included) and React component has one explaining what it's for, and comments throughout explain
  why the code does what it does. Open any class (for example `LoginRateLimiter.java`) to show
  this.

## 6. What we fixed from the Code Version 3 feedback (1 minute)

The feedback asked for four things. Say what each one looks like now and show one file for each.

**No hardcoded values:**
- Limits, timeouts, sizes and repeated messages are named constants at the top of each class, for
  example `LoginThrottle` (10 failures per 15 minutes) and `YouTubeClient` (`WATCH_URL`,
  `RESULTS_PER_CALL`).
- Anything a deployer would change comes from `.env` (`.env.example` lists them all, with safe
  defaults). `DB_POOL_SIZE` and `SECURITY_LOG_MAX_MB` were added in this pass. A bad value, such as
  letters, stops startup with a message naming the setting.
- Security limits stay constants on purpose, so nobody can weaken them by editing a config file.
- The frontend keeps its input limits in `frontend/src/validation.ts`, matching the backend's, and
  the YouTube addresses in `frontend/src/lib/youtube.ts`.

**Single responsibility:**
- `App.main` went from 187 lines to about 45: settings, database, controllers and each background
  job have their own method.
- Login's password step is `AuthController.checkLogin()`. Deleting a user is four small steps in
  `UserRepository`. The quiz answer route is `findQuestion` plus `score`.
- Number checks live in one class, `feed/NumberInput.java`, replacing near-identical copies in
  several controllers.
- Frontend: `FeedPage` went from 778 to about 430 lines by moving data loading into one-job hooks
  (`frontend/src/hooks/`), and `AdminPage` from 1,148 to about 800 by moving its pieces into
  `components/admin/`.

**Resources closed, no leaks:**
- Java has no raw pointers; memory is freed by the garbage collector. The real equivalents are open
  streams, connections, processes, threads and growing in-memory lists, and we checked all of them.
- Every database connection, statement and result set, and every file and network stream, is
  opened in try-with-resources, so it closes even when an error happens.
- Fixed in this pass:
  - a Wikipedia stream left open on a bad reply;
  - the AI writer's thread not stopped at shutdown;
  - a list of failed AI jobs that only ever grew;
  - yt-dlp now killed on every exit path.
- Downloads from outside services are capped at 1 MB, so a huge reply can't fill memory.
- Frontend: every timer, listener and observer is removed when its screen closes (a StudyBox timer
  was fixed).

**Letters in number fields, friendly alerts:**
- Every number the server reads (page numbers, ids, quiz answers, JSON numbers) must be a plain
  whole number. `abc`, `1.5`, `+5`, `NaN`, empty, negative, huge and non-ASCII digits all get a 400
  with a plain sentence, such as "Page must be a whole number from 0 to 100." Never a 500.
- Tested over real HTTP by `NumberInputApiTest`, `AdminNumberInputApiTest` and
  `JsonNumberFieldsTest`.
- Frontend: the two-step code boxes (the app's only number fields) refuse letters, decimals and
  wrong lengths before anything is sent, with the message shown in the form.
- **Show:** on the login code step, type `12a456` and the form explains what's wrong.

## 7. Wrap-up (30 seconds)

- A complete, end-to-end system: a persistent PostgreSQL database with full CRUD, a secure Java
  backend, a React frontend where every feature is wired to the backend, nearly 2,000
  automated tests, and full documentation.
- Next steps if asked: password reset by email (that needs an email service), and more open
  learning sources such as OpenStax.

## If short on time (5 minutes)

- Skip the restart demo in section 2 and the database outage demo in section 5.
- In section 3, show one data structure and one file operation.
- In section 4, do steps 1, 2 and 6 only.
- In section 6, say the four headings and show one file.
