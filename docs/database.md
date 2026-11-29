# Database

PostgreSQL 18, with the schema managed by Flyway. Only the backend connects to it (see
[architecture.md](architecture.md)).

## Tables

The whole schema is in `backend/src/main/resources/db/migration/V1__schema.sql`, grouped the same
way as below. The comments in that file explain each constraint; this is the overview.

### Users and sessions

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `users` | Accounts | Email lowercase and unique, username unique ignoring case, `password_hash` must be Argon2id (`users_password_is_argon2id`), admins can't be banned, a ban needs a reason. `signup_ip` and `last_login_ip` are admin-only | `UserRepository`, `AdminRepository` |
| `sessions` | Login sessions | Only the SHA-256 hash of the cookie token (`sessions_token_is_sha256`). Valid while `expires_at` is in the future and `last_seen_at` is within the idle timeout | `SessionRepository` |

### Topics and interests

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `topics` | Subjects and sub-subjects | Two levels only: `parent_id` null is a subject. `source` is `seeded` or `ai` (typed by a user). `search_query` never goes to the browser. `reviewed_at` null means an AI topic is waiting for review. Names unique ignoring case (`topics_name_lower_idx`) | `TopicRepository`, `AiTopicRepository` |
| `user_interests` | Which topics each user follows | Guests' picks aren't stored | `TopicRepository`, `AiTopicRepository` |

The seeded catalog is 20 subjects, 100 sub-subjects and the **Explore** subject (id 121), where a
typed topic goes when its subject can't be guessed. Ids are written out in the migration so every
database gets the same ones.

### Videos and feedback

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `videos` | Videos fetched from YouTube | `youtube_id` must be 11 characters of `[A-Za-z0-9_-]`. The feed is served from here | `VideoRepository` |
| `user_video_feedback` | Thumbs up/down | One per user and video, `liked` or `disliked` | `VideoRepository` |

### Admin

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `banned_videos` | Video blacklist | Deliberately not a foreign key, so it can block videos we haven't fetched and stops `FeedRefresher` saving them again | `AdminRepository`, `VideoRepository` |
| `admin_actions` | Every ban, unban and topic removal | Kept when the admin's account is deleted (`admin_id` set to null). AI review removals have no admin and no IP | `AdminRepository`, `AiTopicRepository` |

### Watch history, playlists and the Study notebook

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `watch_history` | Videos each user pressed play on | One row per user and video; the repository keeps the newest 25 | `WatchHistoryRepository` |
| `playlists` | Playlists, including each user's Watch later | Name unique per user ignoring case; at most one Watch later each | `PlaylistRepository` |
| `playlist_videos` | Videos in each playlist | | `PlaylistRepository` |
| `saved_videos` | The Study notebook's videos | Separate from playlists | `SavedVideoRepository` |
| `study_notes` | A note per notebook video | Foreign key to `saved_videos`, so removing the video removes the note. At most 2,000 characters | `StudyNoteRepository` |

### Summaries, quizzes and scoring

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `video_study` | The AI summary and quiz for a video | One per video, shared by everyone. `model` says which model wrote it. Deleted with the video | `StudyRepository` |
| `quiz_attempts` | Signed-in users' first answers | `quiz_attempts_one_per_question` makes only the first answer count. If the quiz is deleted, `youtube_id` becomes null and the points stay | `QuizAttemptRepository`, `LeaderboardRepository` |
| `quiz_streaks` | Current streak per user | A `last_day` before yesterday means the streak has ended | `QuizAttemptRepository`, `LeaderboardRepository` |
| `missed_question_clears` | Missed questions a user has since answered right (added in `V2__missed_questions.sql`) | The missed list itself is read from `quiz_attempts`; this only hides cleared ones. Deleted with the user or the quiz | `MissedQuestionRepository` |

### AI topics

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `banned_topic_names` | Names removed by an admin or the AI review | Checked before a typed topic is created | `AiTopicRepository`, `AdminRepository` |

AI topics themselves live in `topics` (`source = 'ai'`).

### Learning progress

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `learning_progress` | Planned / in progress / completed per notebook video | Foreign key to `saved_videos`, so it goes when the video leaves the notebook. `completed_at` is set exactly when completed, and a review can't come before completion | `LearningProgressRepository` |

Almost everything that belongs to a user has `ON DELETE CASCADE` on `user_id`, so deleting an
account removes its data.

## Migrations

Flyway runs every file in `backend/src/main/resources/db/migration` that hasn't been applied yet,
in version order, each time the backend starts (`Database.migrate`).

- **The baseline is `V1__schema.sql`.** On 2026-11-28 the 16 original files
  (`V1__users_and_sessions.sql` to `V16__learning_progress.sql`) were merged into it. It builds
  the same database they did.
- **New changes go in a new file:** `V2__description.sql`, then `V3__...`, and so on. Pick the next
  free number. If two branches both add `V2`, whoever merges second renames theirs.
- **Never edit a migration after it's merged,** `V1__schema.sql` included. Flyway stores a checksum
  of every applied file and refuses to start if one changes.
- **Seeded topics** are added with an `INSERT` in a new migration, like the ones in `V1__schema.sql`.
- **Index every foreign key** that isn't the first column of an existing index. Without one,
  deleting the parent row (banning a video, removing a topic) scans the whole child table while
  holding locks. `V3__performance_indexes.sql` added the ones the original schema was missing.

Files so far:

| File | What it does |
|---|---|
| `V1__schema.sql` | The whole original schema and the seeded topics |
| `V2__missed_questions.sql` | `missed_question_clears`, for the Review tab |
| `V3__performance_indexes.sql` | Indexes measured on a seeded database (2k users, 20k videos, ~100k quiz answers): foreign-key indexes on `youtube_id` in the per-user tables and on `user_interests(topic_id)` (banning a video 21 → 5 ms, removing an AI topic 180 → 12 ms, the admin topic list 121 → 2 ms); a partial index for the missed-questions list; `quiz_attempts_scores_idx`, which lets the weekly leaderboard read only the index; and drops the redundant `saved_videos_user_id_idz` |
- **Put `CHECK` constraints in the migration** to back up the backend's validation
  ([SECURITY.md](../SECURITY.md), "Checklist for new features").

If your local database is from before the merge, the backend stops with a message saying so.
Reset it once (this deletes your local accounts, saved videos and so on):

```powershell
docker compose down
docker volume rm brainfeed_brainfeed-pgdata
docker compose up --build
```

`docker compose down -v` works too, but also deletes the downloaded LLM model and other caches.

If you run the backend or tests from an IDE, delete `backend/target` once (or run `mvn clean`): an
old build there still has copies of the deleted migration files, and Flyway would find two version-1
migrations. `docker compose run --rm backend-tests` already runs `clean` each time.

`db/DatabaseMigrationTest` checks that an old-style database is refused with that message and left
untouched. Every database test also builds the schema from scratch, so a broken migration fails
the test run.

## Looking at the database

The database only accepts connections from your own laptop, and `db` has to be running (the app,
or just `docker compose up -d db`).

### pgAdmin, in the browser

One-time setup: put a password after `PGADMIN_PASSWORD=` in `.env` (a generated secret, or any long
password). Then:

```powershell
docker compose --profile tools up -d pgadmin
```

Open **http://localhost:5050** and log in with `PGADMIN_EMAIL` and `PGADMIN_PASSWORD` from your
`.env`. In the sidebar, open **Servers → BrainFeed (local)** (set up by `pgadmin/servers.json`). It
asks for the database password: that's `DB_PASSWORD` from `.env` (tick "Save password"). Then go to
**Databases → brainfeed → Schemas → public → Tables**. Right-click a table → **View/Edit Data → All
Rows**, or use **Tools → Query Tool** for SQL. Right-click `brainfeed` → **ERD For Database** draws
how the tables connect.

- pgAdmin only starts with `--profile tools`. Stop it with `docker compose stop pgadmin`.
- If your `DB_USER` isn't `brainfeed`, right-click the server → **Properties → Connection** and
  change the username.
- The email and password are only read the first time pgAdmin starts. To change them, run
  `docker volume rm brainfeed_pgadmin-data`.
- It's a local tool only; see SECURITY.md, Known gaps.

### psql, in the terminal

```powershell
docker compose exec db sh -c 'psql -U $POSTGRES_USER -d brainfeed'
```

In Git Bash, if it says `the input device is not a TTY`, put `winpty` in front of the command.

Type SQL at the `brainfeed=#` prompt (`\dt` lists tables, `\d users` describes one, `\q` quits).
Open the prompt first and then type queries. Don't pass a query with `-c "..."`: Windows
PowerShell strips the inner quotes. Some useful ones:

```sql
SELECT id, username, email, is_admin, banned_at FROM users ORDER BY id;      -- accounts
SELECT name, source FROM topics WHERE source = 'ai' ORDER BY created_at;      -- typed topics
SELECT t.name, count(*) FROM videos v JOIN topics t ON t.id = v.topic_id
GROUP BY t.name ORDER BY count(*) DESC LIMIT 10;                             -- topics with the most videos
SELECT youtube_id, summary, model FROM video_study LIMIT 5;                   -- AI summaries
```

Stick to looking. If you change data by hand and break something, `docker compose down -v` resets
the local database (and erases everything in it). To make an account an admin, see "Admin
accounts" in the README.

## Test databases

Repository and API tests run against a real Postgres through `db/TestDatabase`:

- It uses a separate database, `brainfeed_test`, on the same server. It's dropped and recreated once
  per test run, so your real `brainfeed` data is never touched. Leave it alone.
- `TEST_DB_NAME` picks a different name, so two test runs at once don't drop each other's database.
  It must start with `brainfeed_test` and use only `a-z`, `0-9` and `_`.
- The server comes from `TEST_DB_URL`, `TEST_DB_USER` and `TEST_DB_PASSWORD`, which
  `docker-compose.yml` and CI set. Without `TEST_DB_URL` (say, one test run from an IDE) the
  database tests are skipped, unless `REQUIRE_DB_TESTS=true`.
- Call `TestDatabase.reset()` in `@BeforeEach`. It empties everything tests write but keeps the
  seeded topics. Helpers like `addUser("testuser")` and `addVideo(...)` set up rows.

See [testing.md](testing.md) for running them.
