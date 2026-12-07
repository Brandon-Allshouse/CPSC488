# Database

PostgreSQL 18, with the schema managed by Flyway. Only the backend connects to it (see
[architecture.md](architecture.md)).

## Tables

The whole schema is in `backend/src/main/resources/db/migration/R__schema.sql`, grouped the same
way as below. The comments in that file explain each constraint; this is the overview.

### Users and sessions

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `users` | Accounts | Email lowercase and unique, username unique ignoring case, `password_hash` must be Argon2id (`users_password_is_argon2id`), admins can't be banned, a ban needs a reason. `signup_ip` and `last_login_ip` are admin-only and cleared after 90 days (see "IP addresses"). `show_on_leaderboard` (default true) is "Show me on the leaderboard". `daily_goal` is 3, 5, 10 or 20 (`users_daily_goal_allowed`, default 5) | `UserRepository`, `AdminRepository`, `LeaderboardRepository`, `GoalRepository`, `IpRetention` |
| `sessions` | Login sessions | Only the SHA-256 hash of the cookie token (`sessions_token_is_sha256`). Valid while `expires_at` is in the future and `last_seen_at` is within the idle timeout. All of a user's rows are deleted on a ban, a password change and when two-step verification is turned on (for the last two, the browser that asked gets a new one) | `SessionRepository`; `AdminRepository`, `UserRepository` and `MfaRepository` delete them |

### Topics and interests

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `topics` | Subjects, sub-subjects and typed topics | Up to three levels: subject › seeded sub-subject › typed topic (`parent_id` null is a subject). `review_version` is which AI review version last looked at a typed topic (NULL = 1). `source` is `seeded` or `ai` (typed by a user). `search_query` never goes to the browser. `reviewed_at` null means an AI topic is waiting for review. `held_for_admin` means the review couldn't clear it and an admin has to approve it. `listed` is computed by Postgres (`source = 'seeded' OR (reviewed_at IS NOT NULL AND NOT held_for_admin)`): only listed topics are shown to everyone, the rest only to their followers. `reading_hidden` means an admin hid its Quick read. Names unique ignoring case (`topics_name_lower_idx`) | `TopicRepository`, `AiTopicRepository` |
| `user_interests` | Which topics each user follows | Guests' picks aren't stored | `TopicRepository`, `AiTopicRepository` |

The seeded catalog is 23 subjects, 114 sub-subjects and the **Explore** subject (id 121), where a
typed topic goes when its subject can't be guessed. The first list has ids 1-121; Information
Technology, AI and Data Science and the new sub-subjects (added 2026-11-28) start at 1,000,001,
and Cybersecurity (id 37) and Machine Learning (id 38) were moved, keeping their ids. Ids are
written out in the schema file so every database gets the same ones.

### Videos and feedback

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `videos` | Videos fetched from YouTube | `youtube_id` must be 11 characters of `[A-Za-z0-9_-]`. `duration_seconds` (0 to a day, null until looked up) was added later, so it's an `ALTER` under "Changes to existing tables". The feed is served from here | `VideoRepository` |
| `user_video_feedback` | Thumbs up/down | One per user and video, `liked` or `disliked`, at most 1,000 per user (`VideoRepository.MAX_VOTES`). The feed leaves disliked videos out and shows less from their channels (`VideoRepository.page`) | `VideoRepository` |
| `youtube_searches` | One row per YouTube search `FeedRefresher` started, failed ones too | The 80-a-day search budget is counted from here, so restarts don't reset it. Not linked to `topics`, so deleting a searched topic doesn't give its search back. Rows older than two days are deleted as new ones are added | `TopicRepository` |

### Admin

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `banned_videos` | Video blacklist | Deliberately not a foreign key, so it can block videos we haven't fetched and stops `FeedRefresher` saving them again | `AdminRepository`, `VideoRepository` |
| `admin_actions` | Every ban, unban, topic removal, quiz rewrite or report dismissal, Quick read refresh, hide or unhide, flashcard or Quick check rewrite, and picture hidden or allowed again | The allowed actions are `admin_actions_action_check`, kept up to date under "Changes to existing tables". Kept when the admin's account is deleted (`admin_id` set to null, and when they delete it themselves the IP is blanked and `admin_deleted` set). AI review removals have no admin, no IP and `admin_deleted` false. `ip` is cleared after 90 days | `AdminRepository`, `AiTopicRepository`, `UserRepository`, `IpRetention` |

### Watch history, playlists and the Study notebook

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `watch_history` | Videos each user pressed play on | One row per user and video; the repository keeps the newest 25 | `WatchHistoryRepository`; `VideoRepository` reads the viewer's own rows for "fresh first" (by the primary key `(user_id, youtube_id)`, no extra index) |
| `playlists` | Playlists, including each user's Watch later | Name unique per user ignoring case; at most one Watch later each | `PlaylistRepository` |
| `playlist_videos` | Videos in each playlist | | `PlaylistRepository` |
| `saved_videos` | The Study notebook's videos | Separate from playlists | `SavedVideoRepository` |
| `study_notes` | A note per notebook video | Foreign key to `saved_videos`, so removing the video removes the note. At most 2,000 characters | `StudyNoteRepository` |

### Summaries, quizzes and scoring

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `video_study` | The AI summary and quiz for a video | One per video, shared by everyone. `questions` is a JSON array of 1-5, each with a `type` (see "Question types" below). `model` says which model wrote it, `source` whether it read the `transcript` or only the `description` (null on older quizzes). `quiz_version` is the prompt that wrote it (`StudyPrompt.QUIZ_VERSION`: 3 for the mixed-type prompt, 2 for the 5-question multiple-choice one, null for the old 2-question one), and `topped_up_at` when an old quiz had questions added. The transcript itself isn't stored. Deleted with the video | `StudyRepository` |
| `quiz_attempts` | Signed-in users' first answers | `question_index` is the question's place in `video_study.questions` (0-4). `quiz_attempts_one_per_question` makes only the first answer count. If the quiz is deleted, `youtube_id` becomes null and the points stay | `QuizAttemptRepository`, `LeaderboardRepository`; `VideoRepository` reads the viewer's own rows for "fresh first" (through the unique key, which starts with `user_id`) |
| `quiz_streaks` | Current streak per user | `last_day` is the last day counted, answered or frozen. `freezes_held` (0-2, `quiz_streaks_freezes_held_range`) are streak freezes: one is added when a new day takes `current_days` to a multiple of 7. A `last_day` before yesterday means the streak has ended, unless `last_day + freezes_held` reaches yesterday (the freezes will cover the gap) | `QuizAttemptRepository`, `StreakFreezes`, `LeaderboardRepository`, `GoalRepository` |
| `missed_question_clears` | Missed questions a user has since answered right (for the Review tab) | The missed list itself is read from `quiz_attempts`; this only hides cleared ones. Deleted with the user or the quiz | `MissedQuestionRepository` |
| `missed_question_schedule` | When a missed question comes back in the feed's Review cards, and the Review tab's "Due now" filter | One row per user and question once it's been retried wrong: `misses` (1-1000) and `due_at`, 1, 3 then 7 days after `updated_at` (a `CHECK` keeps the gap 1-7 days). No row means due 10 minutes after the miss. A right retry deletes it. Deleted with the user or the quiz | `MissedQuestionRepository`, `ReviewSchedule` |
| `quiz_reports` | Users' reports that a summary or quiz is wrong | One per user and video (primary key), so reporting again replaces it. `reason` is one of four values, `details` is optional one-line text up to 200 characters. Foreign key to `video_study`, so a rewritten or banned quiz takes its reports with it; deleted with the user | `QuizReportRepository`, `AdminRepository` |

**What deleting a quiz does.** Banning a video or rewriting its quiz from the admin page deletes the
`video_study` row, and so does `LatexCleanup` at startup for any saved quiz with LaTeX in it. Its `quiz_reports`,
`missed_question_clears` and `missed_question_schedule` rows, and any open checkpoint's `mastery_checkpoint_questions`,
are deleted with it (`ON DELETE CASCADE`). Its `quiz_attempts` stay, with their points, but `youtube_id` becomes null (`ON DELETE
SET NULL`): the leaderboard still counts them, they leave "Review what you missed" (which joins
`video_study`), and since nulls never clash in `quiz_attempts_one_per_question`, the new quiz can be
answered and scored again.

**Topping up a 2-question quiz (never deleting it).** Quizzes went from 2 questions to 5 on
2026-12-04. Answers point at a question by its place in the list (`question_index`), not by its
text, so replacing an old quiz's questions would make every answer already given point at a
different question. Instead, an old quiz (`quiz_version` null, fewer than 5 questions) is served as
it is while the model writes 5 new questions in the background (`StudyGenerator`, under the
prefetch limits); `StudyParser.toppedUp` adds the ones on new facts after the old ones, and
`StudyRepository.topUp` saves them with one `UPDATE` that only matches if the stored questions are
still exactly the ones it extended (so a quiz rewritten or banned meanwhile is left alone). Its
`quiz_attempts`, points, `missed_question_clears`, `missed_question_schedule` and `quiz_reports` all stay and still mean the
same questions; only questions 2-4 are new and can score. The summary, `source` and `created_at`
stay; `quiz_version` becomes the current version so it's never topped up again, and `topped_up_at` counts it toward
the daily limit. The `CHECK`s on the question count (1-5) and on `question_index` in both tables
(0-4) were replaced under "Changes to existing tables" in `R__schema.sql`. The "still exactly the
ones" comparison leaves out each question's `type`, since old rows have none (see below).

**Question types.** Each question in `video_study.questions` is
`{ question, options, answerIndex, explanation, type }`, where `type` is `multiple_choice` (4
options), `true_false` (options always `["True", "False"]`, `answerIndex` 0 or 1) or `fill_blank`
(a sentence with one `____` and 4 short options). Quizzes saved before 2026-12-07 have no `type`,
which means multiple choice; they're read that way and never rewritten for it (`quiz_version` 2
stays all multiple choice; version 3 has the mix). Every kind is answered by option index, so
`quiz_attempts.choice` and `mastery_checkpoint_questions.choice` keep their 0-3 `CHECK`s, and the
answer routes refuse a choice past the question's own options (2-3 on true/false) with a 400.
`video_study_question_types` (section "Question types in video quizzes" in `R__schema.sql`) backs
the parser up: an unknown `type`, a true/false question without exactly 2 options or any other
without exactly 4 can't be saved. It's `NOT VALID`, so existing rows aren't re-checked at startup
(they were all 4-option multiple choice); every insert and update is.

**Leaderboard speed with hidden users.** The leaderboard query is one statement that sums
`quiz_attempts` (reading only `quiz_attempts_scores_idx` for "this week") and then joins `users`.
Hidden users are filtered in that join (`show_on_leaderboard OR id = viewer`), after the sum, so it
adds almost nothing. Measured on 2026-12-01 with `EXPLAIN ANALYZE` on 500,000 answers from 5,000
users (1 in 10 hidden), medians of 9 runs: all time 30.3 ms before and 29.6 ms after, this week
3.3 ms and 2.8 ms, with the same plan.

### AI topics

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `banned_topic_names` | Names removed by an admin or the AI review | Checked before a typed topic is created | `AiTopicRepository`, `AdminRepository` |

AI topics themselves live in `topics` (`source = 'ai'`).

### Quick reads

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `topic_readings` | Each topic's Quick read from each source: the opening of a Wikipedia article, a Wikibooks or Wikiversity page, an arXiv abstract or an OpenAlex work's abstract, plus a wiki page's lead picture | Primary key `(topic_id, source)`: one row per looked-up topic and source. `source` is `wikipedia`, `wikibooks`, `wikiversity`, `arxiv` or `openalex` (`topic_readings_source_valid`, the same list as `reading/Source.java`; rows from before sources existed are `wikipedia`). `id` is the reading's own id (identity, unique), for other tables to point at one reading; refreshes update the row in place, so it stays. Found means `title`, `extract` and the id its source links by are set: `page_id` for the wikis, `item_key` (an arXiv id like `2301.01234` or an OpenAlex work id like `W4250109367`, only `A-Z a-z 0-9 . / -`) for arXiv and OpenAlex; not found means all are null (retried after 30 days), `topic_readings_found_or_not`. An OpenAlex row also has `item_license` (`cc-by`, `cc-by-sa`, `cc0` or `public-domain`, OpenAlex's names), `authors` (plain text, up to 200 characters) and usually `published_year`; only OpenAlex rows have them (the same `CHECK`). The picture columns `image_url`, `image_width`, `image_height`, `image_license`, `image_artist` (may be null) and `image_file` are all set or all null (`topic_readings_image_complete`), only on found wiki rows; `image_url` must be an `https://upload.wikimedia.org/wikipedia/commons/...` address in the exact shape `reading/WikiImage.URL` allows, `image_file` has no `/`, `:`, `#`, `|`, brackets or control characters, and the sizes are 1 to 4000. Wiki rows saved before pictures (Wikipedia picker version 1, Wikibooks and Wikiversity 2) are due again, so they get their picture at the refresher's usual pace. No URL is stored: the link is built from the id. `CHECK`s cap the lengths and allow no control characters except paragraph breaks. `refresh_requested` is an admin's "Refresh": `ReadingRefresher` takes those first and clears it when it saves. `hidden` is an admin's "Hide" for this one reading. `picker_version` is which version of its source's rules picked the row (`Source.pickerVersion`, NULL counts as 1); a row from an older version is looked up again at once. Deleted with the topic | `ReadingRepository`, `AdminRepository` |

| `blocked_commons_files` | Commons picture files an admin hid ("Hide picture" on the admin page) | Primary key `file_name`, with the same `CHECK` as `topic_readings.image_file`; `id` (identity, unique) is what "Allow picture again" sends, so a file name never goes in a URL. `hidden_from` is the reading it was hidden on (`Photosynthesis - Wikipedia`, 1-120 characters, one line), `reason` 1-200 characters, `blocked_by` is set to null when that admin's account is deleted. Hiding clears the picture columns on every `topic_readings` row with that file; `ReadingRepository.save` leaves a blocked file off when a refresh finds it again, and every query that reads a picture checks this table too (`ReadingRepository.IMAGE_BLOCKED`), so a picture saved in the moment before the block still isn't shown | `AdminRepository`, `ReadingRepository`, `FlashcardRepository` |

An admin can also hide every source's read for a topic: `topics.reading_hidden`. That flag is on
the topic because the topic's Wikipedia row is deleted when its `wikipedia_title` changes, and it
also covers sources that haven't looked the topic up yet. `topic_readings.hidden` hides one
source's read and survives refreshes (the row is updated in place).

`topics.wikipedia_title` sets the article by hand for seeded topics whose name finds the wrong
one (the `wanted` list in `R__schema.sql`, e.g. Space -> "Outer space").

### Flashcards

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `flashcard_sets` | One AI-written set per Quick read, shared by everyone | `reading_id` (foreign key to `topic_readings.id`: one reading of one topic from one source) is `NOT NULL UNIQUE`, so a reading has one set and the unique index serves the foreign key. Created after "Changes to existing tables" in `R__schema.sql`, since that's where `topic_readings.id` is added. `title` is the reading's title when the set was written (one line, 1-300 characters); a set only counts while it equals the reading's current title, so one whose row a refresh filled with another page or paper is left out of the feed and rewritten by `FlashcardWriter`. `model` says which model wrote it. Deleted with the reading or its topic. `flashcard_sets_created_at_idx` serves the daily limit and the admin list. Sets written per video before flashcards moved into the feed, and their `youtube_id` and `source` columns, are removed under "Cleanup" | `FlashcardRepository`, `DeckRepository` |
| `flashcards` | The cards of a set, in order | `position` 0-9, `front` 1-150 and `back` 1-300 characters, no control characters (the same limits `FlashcardParser` checks). `flashcards_one_per_position` is also the index for `set_id`. Deleted with the set | `FlashcardRepository`, `DeckRepository` |
| `user_flashcards` | Each user's deck ("My flashcards") and Leitner state | Primary key `(user_id, card_id)`. `box` 1-5, `due_at`, `reviewed_at`, `added_at`. At most 500 per user (`DeckRepository.MAX_CARDS`), counted under a lock on the user's row. Deleted with the user, or with the card (a rewritten set or banned video). `user_flashcards_card_id_idx` serves that cascade and `user_flashcards_due_idx` the deck list | `DeckRepository`, `FlashcardRepository` (admin counts) |

When an admin rewrites a set, the set, its cards and everyone's saved copies go (`ON DELETE
CASCADE`), so a bad card never stays in someone's deck. The next request for that video or reading
writes a new set.

### Quick checks

All three are in their own "Quick checks" section near the end of `R__schema.sql`.

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `quick_check_sets` | One AI-written set of 2-3 questions per Quick read, shared by everyone | Like `flashcard_sets`: `reading_id` is `NOT NULL UNIQUE` (foreign key to `topic_readings.id`, `ON DELETE CASCADE`), `title` is the reading's title when written, `model` which model wrote it. `prompt_version` (at least 1) is the `QuickCheckPrompt.VERSION` that wrote it: a set counts only while its title equals the reading's and its version is the current one, otherwise it's left out of the feed and `QuickCheckWriter` writes it again. `quick_check_sets_created_at_idx` serves the daily limit and the admin list | `QuickCheckRepository` |
| `quick_checks` | The questions of a set, in order | `position` 0-2; `question` 1-300, `option_0` to `option_3` 1-200 and `explanation` 1-500 characters, no control characters (the same limits `QuickCheckParser` checks); `answer_index` 0-3; `quick_checks_options_differ` refuses two options that are the same apart from case. Options are stored already shuffled. `quick_checks_one_per_position` is also the index for `set_id`. Deleted with the set | `QuickCheckRepository` |
| `quick_check_answers` | Each signed-in user's answer to a question | Primary key `(user_id, check_id)`, so one row per user and question. `choice` (0-3), `correct` and `answered_at` are the **first** answer and never change; answering again only moves `last_answered_at` (a `CHECK` keeps it at or after `answered_at`), which keeps the question out of that user's feed for 30 days. Practice only: never read for points or the leaderboard. A right first answer counts once toward the daily goal (`LearningActions`, through the partial index `quick_check_answers_goal_idx` on `(user_id, answered_at) WHERE correct`). Deleted with the user or the question (`quick_check_answers_check_id_idx` serves that cascade) | `QuickCheckRepository`, `LearningActions` |

When an admin rewrites a set, the set, its questions and everyone's answers go (`ON DELETE
CASCADE`); the writer makes a new set on a later run.

### Topic mastery

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `topic_mastery` | Each user's stored level per topic | Primary key `(user_id, topic_id)`. Only written when a checkpoint finishes: `level` 1-5, `level_reached_at` (right answers count toward the next checkpoint from here) and `last_failed_at` (starts the 1 hour wait). Level 1 without a checkpoint isn't stored; it's read from `quiz_attempts`. Deleted with the user or the topic; `topic_mastery_topic_id_idx` serves the topic cascade | `MasteryRepository` |
| `mastery_checkpoints` | Each checkpoint or placement started | `kind` is `level` (from `from_level` 1-4 to the next) or `placement` (a test-out from 0 or 1 straight to level 2; added with `ADD COLUMN IF NOT EXISTS`, older rows are `level`), checked together with `from_level` by `mastery_checkpoints_from_level_check`. The day between placements in a topic is counted from these rows. `started_at`, `expires_at` (30 minutes later; a `CHECK` caps it at an hour), `finished_at` and `result` (`passed`, `failed`, `expired`, `void`), set together. `mastery_checkpoints_one_open` is a partial unique index: one open checkpoint per user. `mastery_checkpoints_user_started_idx` serves the 10-a-day count and the user foreign key. Deleted with the user or the topic | `MasteryRepository` |
| `mastery_checkpoint_questions` | The 5 questions of a checkpoint and the answers given | Primary key `(checkpoint_id, position)`. Points into a quiz by `youtube_id` and `question_index`, like `quiz_attempts`; the answer key stays in `video_study` and is read when grading. `choice`, `correct` and `answered_at` are set together. Foreign key to `video_study` with `ON DELETE CASCADE`, so a rewritten or banned quiz takes its questions out of open checkpoints, which are then graded on the rest | `MasteryRepository` |

Checkpoint answers never touch `quiz_attempts`, so they can't change points or the leaderboard.
The feed reads these tables and `quiz_attempts` as of the moment a visit started to bring a few
videos forward ("Mastery in the feed" in api.md); that needs no table of its own, since answers and
passes keep their times. The existing indexes cover it (`quiz_attempts_one_per_question` starts
with `user_id`).

### Daily goal and streak freezes

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `flashcard_review_days` | How many flashcards each user reviewed on a UTC day, for the daily goal | Primary key `(user_id, day)`; `reviews` at least 1. Added to with an upsert in the same transaction as the review (`DeckRepository.review`), so parallel reviews each count. Only today's row is read, so the next review deletes older ones. Deleted with the user | `DeckRepository`, `LearningActions` |
| `streak_freezes_used` | The UTC days a streak freeze was spent on | Primary key `(user_id, day)`, so a day can't be frozen twice. Written by `StreakFreezes.apply` under the user's row lock. The goal shows the last 30 days. Deleted with the user | `StreakFreezes`, `GoalRepository` |

The rest of today's learning actions are counted from tables that already keep a time per user:
right first answers in `quiz_attempts`, `missed_question_clears.cleared_at` and right
`mastery_checkpoint_questions` (found through `mastery_checkpoints_user_started_idx`: a checkpoint
lasts at most an hour, so one answered today started no earlier than 23:00 the day before). A
flashcard review only moves its card's box, so it needed its own count. Right first Quick check
answers are counted from `quick_check_answers.answered_at`.

### Learning progress

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `learning_progress` | Planned / in progress / completed per notebook video | Foreign key to `saved_videos`, so it goes when the video leaves the notebook. `completed_at` is set exactly when completed, and a review can't come before completion | `LearningProgressRepository` |

### Two-step verification

| Table | What it holds | Notes | Used by |
|---|---|---|---|
| `user_mfa` | Each user's authenticator app secret | One row per user. `secret_encrypted` is AES-256-GCM with `MFA_ENCRYPTION_KEY` (49 bytes: version, nonce, secret, tag; `user_mfa_secret_size`); the key is never in the database. `enabled_at` null means setup is waiting for its first code. `last_used_step` is the newest 30-second step a code was accepted for, so a code can't be used twice | `MfaRepository`; `UserRepository` reads `enabled_at` in the login lookup |
| `mfa_recovery_codes` | One-time recovery codes | Only an HMAC-SHA-256 of each code (`mfa_recovery_codes_hash_is_hmac`). `used_at` is set when one is used. Replaced as a set | `MfaRepository` |
| `mfa_pending_logins` | Logins whose password was right, waiting for the code | Only the SHA-256 of the cookie token, 5 minutes, deleted when used, after 5 wrong codes (`failed_attempts`), on a password change or when two-step verification is turned on or off. Expired rows are cleaned up whenever a password asks for a code | `MfaRepository` |

Turning two-step verification off deletes the user's rows in all three tables. Changing the
password keeps it on.

Everything that belongs to a user has `ON DELETE CASCADE` on `user_id`, so deleting an account
removes its data. The five places that only record who did something (`topics.created_by`,
`banned_videos.banned_by`, `banned_topic_names.banned_by`, `blocked_commons_files.blocked_by`, `admin_actions.admin_id`) are set to
null instead, so the bans and the audit log stay. `SchemaTest` fails if a new reference to `users`
does neither. Users delete their own account with `DELETE /api/me/account` (`UserRepository.delete`),
which also blanks what the audit log kept about them: a ban or unban of that user gets the target
`deleted account` instead of `username (#id)`, and a deleted admin's actions lose their IP. The
last admin can't be deleted. Deleting by hand (`DELETE FROM users WHERE id = ...` in psql) does the
cascades but not that cleanup.

### IP addresses

Three columns hold IP addresses: `users.signup_ip`, `users.last_login_ip` and `admin_actions.ip`.
They're personal data, so they're kept for 90 days (`IpRetention.KEEP` in
`privacy/IpRetention.java`) and then set to null. Each one is aged by its own time: the sign-up IP
by `users.created_at`, the last-login IP by `users.last_login_at` (a new login writes a fresh IP
and time) and an admin action's IP by `admin_actions.created_at`. The times and the rows stay, so
the admin page still shows when someone signed up or last logged in, and the audit log keeps every
action; a cleared IP shows as blank or "Unknown". An IP written exactly 90 days ago is cleared by
the next day's run.

The backend runs the cleanup at startup and then once a day on its own thread (`ip-retention`), so
a laptop that was off catches up the next time it starts. A failed run is logged and tried again
the next day. A new column that stores an IP needs a line in `IpRetention.clearOld` and a test in
`IpRetentionTest`. The security log file also has IPs; it rotates by size instead (SECURITY.md,
gap 19).

## Migrations

There is **one schema file**, `backend/src/main/resources/db/migration/R__schema.sql`, and it stays
the only one. Edit it in place for every change. Don't add `V2__...`-style migration files:
`SchemaTest` fails if anything else appears in that folder.

How it works: the `R__` prefix makes it a Flyway *repeatable* migration. Each time the backend
starts (`Database.migrate`), Flyway compares the file's checksum with the one it ran last, and if
the file changed, it runs the whole file again, on new and existing databases alike. Nobody has to
reset their database to get a schema change, and existing data stays.

The catch is that **every statement must be safe to run twice**, against a database that already
has tables and data:

| To add | Write |
|---|---|
| A table | `CREATE TABLE IF NOT EXISTS ...`, with its constraints inline |
| A column to an existing table | `ALTER TABLE t ADD COLUMN IF NOT EXISTS ...` under "Changes to existing tables" |
| A constraint to an existing table | a `DO` block that checks `pg_constraint` first (Postgres has no `ADD CONSTRAINT IF NOT EXISTS`) |
| An index | `CREATE [UNIQUE] INDEX IF NOT EXISTS ...` |
| A seeded topic | a row in the newer seed `INSERT`s after Explore, with the next id after the highest from 1,000,001 up (typed topics use the counter, capped at 999,999, so the ranges never meet). They end in `ON CONFLICT ((lower(name))) DO UPDATE ... WHERE topics.source = 'ai'`, which turns a typed topic with that name into the seed in place. The first list (ids 1-121) stays as it shipped |
| Removing something | `DROP ... IF EXISTS` under "Cleanup" at the end |

Editing a `CREATE TABLE` only changes *new* databases, since `IF NOT EXISTS` skips a table that's
already there. So a change to an existing table always needs its own `ALTER` below as well. The
file's header has the same list.

Other rules:

- **Put `CHECK` constraints in the schema** to back up the backend's validation
  ([SECURITY.md](../SECURITY.md), "Checklist for new features").
- **Index every foreign key** that isn't the first column of an existing index. Without one,
  deleting the parent row (banning a video, removing a topic) scans the whole child table while
  holding locks. The `youtube_id` and `topic_id` indexes were added on 2026-11-28 after measuring a
  seeded database (2k users, 20k videos, ~100k quiz answers): banning a video went from 21 to 5 ms,
  removing an AI topic from 180 to 12 ms, and the admin topic list from 121 to 2 ms. The ones on
  `created_by`, `banned_by` and `admin_id` followed on 2026-11-29. `SchemaTest` fails if a foreign
  key has no index.
- Test a change with `docker compose run --rm backend-tests`. `SchemaTest` runs the file a second
  time on a database with data and checks nothing changed, and `DatabaseMigrationTest` checks that
  an older database catches up and keeps its data.

**History.** The schema used to be versioned files: 16 of them, merged into `V1__schema.sql` on
2026-11-28, then `V2` and `V3` the same day, then everything moved into `R__schema.sql`. Databases
made with any of those still start: their history rows for the old files are ignored
(`ignoreMigrationPatterns` in `Database.migrate`), and `R__schema.sql` adds whatever they're
missing. You don't need to reset anything.

If you run the backend or tests from an IDE, delete `backend/target` once (or run `mvn clean`): an
old build there can still hold copies of the deleted files. `docker compose run --rm backend-tests`
already cleans it on every run.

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
  seeded topics. Helpers like `addUser("testuser")`, `makeAdmin(id)` (with two-step verification on, as the admin
  routes need) and `addVideo(...)` set up rows.

See [testing.md](testing.md) for running them.
