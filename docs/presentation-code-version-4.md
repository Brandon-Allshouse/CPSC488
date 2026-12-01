# Code Version 4 presentation guide

A 5 to 10 minute walkthrough of BrainFeed against the Code Version 4 requirements. Times add up
to about 8 minutes; the "if short on time" notes bring it down to 5.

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
  It's safe to run more than once, and the backend runs it automatically on startup.
- **Persistence:** the data lives in a Docker volume, so it survives restarts and rebuilds.

**Show:**
- Scroll through `R__schema.sql`: tables, `CHECK` constraints, foreign keys with
  `ON DELETE CASCADE`, and the seed data.
- Persistence: like a video, run `docker compose restart backend db`, reload the page, and the
  like is still there.

**CRUD on the core entities** (show two or three live):

| Entity | Create | Read | Update | Delete |
|---|---|---|---|---|
| User account | Sign up | Account page | Change username or password | Delete account |
| Playlists | New playlist | Your videos | Add or remove videos | Delete playlist |
| Notebook and study notes | Save a video, write a note | Notebook | Edit the note | Remove |
| Interests | Pick topics | Feed | Change picks | Unpick |
| Thumbs up/down | Vote | Feed weighting | Change vote | Clear vote |
| Watch history | Play a video | History list | (none) | Remove one or clear all |
| Quiz reports | Report a quiz | Admin list | (none) | Dismiss or rewrite |

## 3. Requirement 2: backend logic, data structures and security (2 minutes)

**Modular functions:** 69 API routes in packages by feature: `auth`, `feed`, `study`, `progress`,
`review`, `reading`, `saved`, `history`, `learning`, `admin`, `export`, `privacy`, `topics`. That
is far past the 15-function minimum. The full list is in docs/api.md.

**Data structures and algorithms** (pick two to show):
- `auth/LoginRateLimiter.java`: a map of per-user and per-IP queues of timestamps (`ArrayDeque`)
  makes a sliding-window rate limit, with a cap on how many keys it keeps in memory.
- `study/StudyGenerator.java`: a `PriorityQueue` decides which AI summary is written next, so a
  video someone is watching goes before background prefetches.
- `feed/VideoRepository.java`: a weighted random shuffle (Efraimidis–Spirakis) shows channels you
  disliked less often, without hiding them completely.
- `topics/TopicMatcher.java`: typo-tolerant topic matching using edit distance, so "algebra 2"
  and "Algebra II" find the same topic.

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
- Role-based access: `/api/me` routes need a login, and `/api/admin` routes need an admin.
  `AccessControlTest` checks every one of them.
- Optional two-step verification: authenticator-app codes plus one-time recovery codes.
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
   audit log and download it as CSV.

Point out the real-time formatted output as you go: tables, search results, badges, and the
loading, empty and error states ("Try again" buttons) instead of blank screens.

## 5. Requirement 4: testing, error handling and documentation (1.5 minutes)

**Testing:**
- Over 1,100 backend JUnit tests, run against a real PostgreSQL test database, and about 700
  frontend Vitest tests.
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
- The frontend shows a message and a way to retry, never a blank page.
- Optional demo: `docker compose stop db`, click around and the app shows the "can't reach the
  database" message without crashing, then `docker compose start db` and the next click works.
  (Rehearsed 2026-12-01: 503 after 5 s, back to normal as soon as the database was healthy.)

**Documentation:**
- `README.md`: setup, database configuration, the "Database script", "Libraries" and "Test logins"
  sections (with the one-command script).
- `docs/`: the API reference, database, architecture, frontend, AI features and testing.
- `SECURITY.md`: every security control, mapped to NIST and OWASP, plus known gaps.
- Code comments: every class has one explaining what it's for, and comments throughout explain
  why the code does what it does. Open any class (for example `LoginRateLimiter.java`) to show
  this.

## 6. Wrap-up (30 seconds)

- A complete, end-to-end system: a persistent PostgreSQL database with full CRUD, a secure Java
  backend, a React frontend where every feature is wired to the backend, more than 1,800
  automated tests, and full documentation.
- Next steps if asked: password reset by email (that needs an email service), and more open
  learning sources such as OpenStax.

## If short on time (5 minutes)

- Skip the restart demo in section 2 and the database outage demo in section 5.
- In section 3, show one data structure and one file operation.
- In section 4, do steps 1, 2 and 6 only.
