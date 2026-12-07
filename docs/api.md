# API reference

Every endpoint the backend serves, with request and response shapes. The package map in
[architecture.md](architecture.md#backend-packages) says which controller handles each area.

## Rules for every endpoint

- Request and response bodies are JSON. Errors look like `{ "error": "message safe to show the user" }`;
  anything unexpected is a generic `500` with no details. While the database can't be reached,
  every route that needs it answers `503 { error }` within about 5 seconds ("We can't reach the
  database right now. Try again in a moment.").
- Every POST, PUT, PATCH and DELETE must send `Content-Type: application/json`, even with no body
  (`415` otherwise), and an `Origin` header, if present, must be in `ALLOWED_ORIGINS` (`403`
  otherwise). The frontend's `request()` in `api/client.ts` handles this.
- Bodies are at most 16 KB, and unknown JSON fields are a `400`.
- Numbers have to be whole numbers in range. In a query string or path (`?page=`, `?seed=`,
  `?topics=`, playlist ids, admin user and topic ids, `?limit=`) they're plain digits with an optional `-`, and in JSON (`topicIds`,
  `question`, `choice`) real JSON numbers. Anything else, like `abc`, `1.5`, `+1`, `"1"`, `-1`
  where it can't be negative, or `99999999999999999999`, is a `400` with a message saying what's
  expected ("Page must be a whole number from 0 to 100."), never a `500`.
  JSON true/false fields (`showOnLeaderboard`, `asTyped`) must be real `true` or `false`. The
  shared checks are in `feed/NumberInput.java`.
- `/api/me/...` routes need a login (`401` otherwise) and always act on the user from the session
  cookie. `/api/admin/...` routes also need an admin with two-step verification on (`403 { error: "Admins only." }`
  for others, and `403 { error: "Turn on two-step verification on the Account page to use the admin
  tools." }` for an admin without it).
- Going over a rate limit is a `429` with a message saying to wait a minute. Each endpoint's limit
  is listed with it; they're counted per IP address (an IPv6 address by its /64), some per account
  too, and before the request is checked, so bad requests count as well.
- `GET /api/health` returns `{ "status": "ok" }`.

When you add a route, add it here and, for `/api/me` and `/api/admin`, to `AccessControlTest`
(see [testing.md](testing.md#the-accesscontroltest-rule)).

## Auth API

| Method | Path                 | Body                            | Success response                                   |
|--------|----------------------|---------------------------------|----------------------------------------------------|
| POST   | `/api/auth/register` | `{ email, username, password }` | `201 { user }`, and logs in (sets session cookie)  |
| POST   | `/api/auth/login`    | `{ email, password }`           | `200 { user }`, and sets session cookie. With two-step verification on: `200 { mfaRequired: true }` and a pending-login cookie instead (no session yet) |
| POST   | `/api/auth/mfa`      | `{ code }` (6-digit app code or a recovery code) | `200 { user }`, and sets session cookie. `401` wrong code, no or expired pending login, or 5 wrong codes |
| POST   | `/api/auth/logout`   | none                            | `204`, and ends the session                        |
| GET    | `/api/auth/me`       | none                            | `200 { user }`, or `401` if not logged in          |
| DELETE | `/api/me/account`    | `{ password, code? }` (login required) | `204`; deletes the account for good, ends all its sessions and clears the cookie. With two-step verification on, `code` (an app code or a recovery code) is required: `400` missing, `403` wrong, `429` too many |
| PUT    | `/api/me/password`   | `{ currentPassword, newPassword, code? }` (login required) | `204`; signs out every other device and gives this browser a new session cookie. `403` wrong current password. Wrong passwords share the login limits (`429`). With two-step verification on, `code` is required (`400` missing, `403` wrong); it's checked after the new password passes the rules, so a rejected password doesn't use the code up |
| PUT    | `/api/me/username`   | `{ username, password }` (login required) | `200 { user }` with the new username. `403` wrong password, `409` taken |

`user` is `{ id, email, username, createdAt, admin }`. Other error codes: `400` invalid input, `403`
account banned (login only, and only after the right password), `409` email or username taken, `429`
too many attempts. The session cookie is `brainfeed_session` locally and `__Host-brainfeed_session`
with `COOKIE_SECURE=true`.

Deleting an account needs the current password even with a valid session: `400` if it's missing,
`403` if it's wrong (not `401`, since the session is fine), `429` after too many wrong ones (they
count against the same 10-per-15-minutes limits as failed logins for that account and IP), and
`409` for the last admin, who has to make someone else an admin first. Everything the user owns is
deleted with the account (see the note after the last table in [database.md](database.md#two-step-verification)), and the admin log
keeps its entries without their name or IP.

### Two-step verification

An authenticator app code (TOTP: SHA-1, 6 digits, 30-second steps) asked for after the password.
See SECURITY.md, "Two-step verification", for the rules behind it.

| Method | Path                         | Body                    | Success response |
|--------|------------------------------|-------------------------|------------------|
| GET    | `/api/me/mfa`                | none                    | `200 { enabled, recoveryCodesLeft }` |
| POST   | `/api/me/mfa/setup`          | `{ password }`          | `200 { secret, uri, qr: { size, rows } }`: the base32 secret, its `otpauth://` link and the QR code as `size` strings of `0`/`1`. Nothing changes for login yet. `403` wrong password, `409` already on |
| POST   | `/api/me/mfa/enable`         | `{ code }`              | `200 { recoveryCodes }`: turns it on; the 10 codes are only ever in this response. Signs out every other device (and ends logins waiting for a code) and gives this browser a new session cookie. `403` wrong code, `409` setup not started |
| POST   | `/api/me/mfa/recovery-codes` | `{ password, code }`    | `200 { recoveryCodes }`: 10 new codes, the old ones stop working. `403` wrong password or code, `409` it's off |
| DELETE | `/api/me/mfa`                | `{ password, code }`    | `204`: turns it off and deletes the secret and recovery codes. `403` wrong password or code, `409` it's off |

Logging in with it on takes two requests. `POST /api/auth/login` with the right password answers
`{ "mfaRequired": true }` and sets `brainfeed_mfa` (`__Host-brainfeed_mfa` with
`COOKIE_SECURE=true`): `HttpOnly`, `SameSite=Strict`, 5 minutes. Then `POST /api/auth/mfa` with a
code swaps it for the session cookie. The pending login works once, and 5 wrong codes end it (enter
the password again). A wrong password gets the usual `401` whether or not the account has two-step
verification. `code` can be the 6-digit code (spaces are ignored) or a recovery code
(`abcd-efgh-ijkl-mnop-qrst-uvwx`, any case, dashes optional). Wherever a code is checked, a code
already used is refused, and guesses are limited to 10 per account per 15 minutes, 100 per account a
day and 20 per IP per 15 minutes (`429`). Passwords count against the login limits as usual.

## Feed API

| Method | Path                | Body / query                       | Success response                                         |
|--------|---------------------|------------------------------------|----------------------------------------------------------|
| GET    | `/api/topics`       | none                               | `200 { topics: [{ id, name, parentId, ai, waiting }] }`  |
| GET    | `/api/me/interests` | none (login required)              | `200 { topicIds }`, empty if none picked yet             |
| PUT    | `/api/me/interests` | `{ topicIds }` (login required)    | `200 { topicIds }`; replaces all of the user's interests. `topicIds` is a list of 1-200 whole numbers (`"7"` and `7.5` are a `400`), all real topics |
| GET    | `/api/me/video-feedback` | none (login required)         | `200 { likedVideos, dislikedVideos }`                    |
| PUT    | `/api/me/video-feedback/{youtubeId}` | `{ feedback: "liked" or "disliked" }` (login required) | `204`; saves the user's choice. `409` for a new vote when the user already has 1,000 likes and dislikes |
| DELETE | `/api/me/video-feedback/{youtubeId}` | none (login required)          | `204`; clears the user's choice                          |
| GET    | `/api/feed`         | `?topics=1,2&seed=123&page=0`, guests add `&disliked=id,id&liked=id,id` | `200 { videos, nextPage, fetching }`; see below. `seed` is any whole number and `page` 0-100, both 0 when left out or blank |
| GET    | `/api/readings`     | `?topics=1,2&seed=123` (seed optional) | `200 { readings: [{ id, topicId, topicName, source, sourceName, title, extract, url, license, licenseUrl }] }`; see "Quick reads" |

Topics come in up to three levels. A subject (Math) has `parentId: null`; a sub-subject (Algebra 2)
has its subject's id; a topic a user typed can also sit under a seeded sub-subject (Cybersecurity ›
Security Certifications › CISSP). Asking for a topic's id in `/api/feed` or saving it as an
interest includes everything under it. The list comes back with subjects first (A to Z), then the
rest in id order (sub-subjects in the order they're usually learned). `ai` is true for topics a
user added by typing them (see "Topic finder API"). `waiting` is true for a typed topic the AI
review hasn't passed yet (or held for an admin): only the people who follow it get it in this list,
and anyone else sending its id to `/api/feed` or `/api/me/interests` gets `400 Unknown topic.`, the
same as for an id that doesn't exist. Picking a subject never brings in someone else's waiting topic.
To add a seeded topic, see [database.md](database.md#migrations).

The topic list and feed are public, so guests can use them; guests' interests stay in the browser.
`nextPage` is null at the end. `fetching` is true when some of the topics have never been searched
and that search is happening now, so ask for page 0 again in a few seconds.
A `video` is `{ youtubeId, title, channelTitle, topicId, publishedAt, durationSeconds }`; `durationSeconds`
is null for videos saved before lengths were looked up (they get one at their topic's next refresh).
Videos can be any length: short clips and full lessons are mixed. Pages hold 10 videos. The
feed comes in a shuffled order, and the same `seed` always gives the same order (as long as the
viewer's votes stay the same, see below), so keep it while scrolling. Videos are served from our database (each topic is re-searched about once a week by
`FeedRefresher`, see [architecture.md](architecture.md#youtube-quota)), so browsing never spends
YouTube search quota. Serving a page also lines up AI summaries for its first 5 videos in the
background (see [ai-features.md](ai-features.md#when-it-runs)). Saved video feedback requires a signed-in account and is private
to that account. The feedback endpoint returns saved videos as `{ youtubeId, title, creator }`.
Guests can vote too, but only in their browser (see "Thumbs in the feed").

**Rate limits** (`429`, counted per minute; see `FeedController` for how the numbers were chosen):

| Endpoints | Per IP | Per account |
|---|---|---|
| `GET /api/feed` | 1,200 | none |
| `GET /api/topics`, `/api/me/interests`, `/api/me/video-feedback` (shared) | 600 | none |
| `GET /api/readings` | 600 | none |
| `PUT /api/me/interests`, `PUT` and `DELETE /api/me/video-feedback/{youtubeId}` (shared) | 600 | 120 |

A fast scroller asks for about 6 feed pages a minute, and even a long session with a vote on every
page stays under 600, so nobody using the app normally gets near these. They're high per IP because
a campus or a household can share one address. A request the account limit refuses doesn't count
against the IP.

### Thumbs in the feed

The feed uses the viewer's thumbs (`VideoRepository.page`):

- **Disliked videos are left out.** Clearing the dislike brings the video back.
- **Disliked channels come up less, not never.** Each video from a channel gets weight
  1 / (1 + 3 × net dislikes), where net dislikes = that channel's disliked videos minus its liked
  ones (0 to 10). A video of weight w comes before a normal one w / (1 + w) of the time, so after
  one dislike that's 1 time in 5 instead of 1 in 2, and after two 1 in 8. In a feed that was half
  that channel, it gets about 2 of the first 10 instead of 5.
  A liked video from the same channel cancels a dislike. Channels are matched by name.
- **It's still one stable order per seed.** The shuffle is weighted (each video's sort key is
  ln(u) / weight, with u from the same seeded hash as the plain feed), so pages never overlap or
  skip while the votes stay the same. A vote reorders everything, so after one the frontend asks
  for page 0 again with the same seed and skips videos it already shows. That way nothing that
  moved into the pages already loaded is missed.

Signed-in users' votes come from the database. Guests' votes stay in their browser
(`lib/guestVotes.ts`, the newest 50 likes and 50 dislikes) and are sent as `disliked` and `liked`:
comma-separated YouTube ids, at most 50 each, or a `400`. A signed-in user's `disliked` and `liked`
parameters are ignored, since the session decides whose votes count. Signing in deletes the
browser's guest votes rather than copying them to the account, since on a shared computer they
may be someone else's.

### Quick reads

`/api/readings` returns up to 30 Quick reads for the topics and everything under them (the same
topics the feed covers). A topic can have one from each source: the opening of its Wikipedia
article, of a Wikibooks or Wikiversity page, an arXiv abstract, or the abstract of an OpenAlex
research work. `title` is the page's or paper's title and `extract` is a few whole sentences (at most 700 characters, paragraphs separated
by a blank line), both plain text. The other fields:

| Field | Meaning |
|---|---|
| `id` | The reading's own id (`topic_readings.id`); it stays the same when the reading is refreshed |
| `source` | `wikipedia`, `wikibooks`, `wikiversity`, `arxiv` or `openalex` |
| `sourceName` | How to credit it: `Wikipedia`, `Wikibooks`, `Wikiversity`, `arXiv`, `OpenAlex` |
| `url` | Always built by the backend from the source's fixed site and a checked id: `https://en.wikipedia.org/?curid=<n>`, `https://en.wikibooks.org/?curid=<n>`, `https://en.wikiversity.org/?curid=<n>`, `https://arxiv.org/abs/<arXiv id>` or `https://openalex.org/works/W<n>` |
| `license`, `licenseUrl` | `CC BY-SA 4.0` (the wikis), `CC0 1.0` (arXiv), or an OpenAlex work's own: `CC BY`, `CC BY-SA`, `CC0 1.0` or `Public domain`; and the license's page on creativecommons.org |
| `authors`, `year` | OpenAlex only (null otherwise): up to three author names then "and others", plain text, and the publication year or null. CC BY asks us to credit the authors |
| `image` | The wiki page's lead picture, or null (always null for arXiv and OpenAlex): `{ url, width, height, license, artist, file, filePage }`. `url` is always on `https://upload.wikimedia.org/wikipedia/commons/...`; `width`/`height` are the size to show it at; `license` is Commons' short name (`CC BY-SA 4.0`, `CC0`, `Public domain`...); `artist` is plain text or null; `file` is the Commons file name and `filePage` its page, `https://commons.wikimedia.org/wiki/File:<name>`, built by the backend. Show the credit with the picture (see SECURITY.md, "Pictures from Wikimedia Commons") |

The fields from before sources were added (`topicId`, `topicName`, `title`, `extract`, `url`) are
unchanged. The order is shuffled by `seed`, so pass the feed's seed, and takes turns between
sources (one from each source, then the next one from each...). Two topics that found the same
page show it once, and typed topics only get one after their AI review. The frontend shows one
after every 5 videos, each once.

It's public like the feed, and it only reads the `topic_readings` table: no request ever makes
the backend contact a source. `ReadingRefresher` fills that table in the background (see
[architecture.md](architecture.md#quick-reads)). Topic ids follow the feed's rules (1 to
200 numbers, otherwise a `400`); ids that aren't topics just match nothing. A topic without a
reading yet (or with nothing that clearly fits) simply has none from that source, and an admin can
hide one source's reading or all of a topic's (see the Admin API).

## Watch history API

A video goes into the history when the user presses its play button. Scrolling past it doesn't
count. Each user keeps their newest 25: watching a video again moves it back to the top, and older
ones are deleted. The history is private (admins can't see it either), is deleted with the account,
and loses a video if an admin bans it. All endpoints need a login and answer `401` otherwise.

| Method | Path                                  | Body | Success response                                                         |
|--------|---------------------------------------|------|--------------------------------------------------------------------------|
| GET    | `/api/me/watch-history`               | none | `200 { videos: [{ youtubeId, title, creator, watchedAt }], limit: 25 }`, newest first |
| PUT    | `/api/me/watch-history/{youtubeId}`   | none | `204`; records a play. `404` if the video isn't in our database          |
| DELETE | `/api/me/watch-history/{youtubeId}`   | none | `204`; removes one video. `404` if it wasn't in the history              |
| DELETE | `/api/me/watch-history`               | none | `204`; clears the whole history                                          |

Rate limits (`429`, the same numbers as playlists): loading the history, 600 a minute per IP; the
three changes together, 600 a minute per IP and 120 per account.

## Playlists API

Saved videos live in playlists. Every user has a "Watch later" playlist, made automatically the
first time their playlists are loaded, which can't be deleted or renamed. On top of that they can
make up to 50 playlists of their own, each holding up to 500 videos. Playlists are private: all
endpoints need a login (`401` otherwise), the user always comes from the session cookie, and a
playlist id that belongs to someone else gets the same `404` as one that doesn't exist.

| Method | Path                                          | Body       | Success response                                                       |
|--------|-----------------------------------------------|------------|------------------------------------------------------------------------|
| GET    | `/api/me/playlists`                           | none       | `200 { playlists }`, Watch later first, then A to Z                    |
| POST   | `/api/me/playlists`                           | `{ name }` | `201 { playlist }`. `409` if the name is taken or they already have 50 |
| DELETE | `/api/me/playlists/{id}`                      | none       | `204`. `404` if it isn't theirs, or it's Watch later                   |
| PUT    | `/api/me/playlists/{id}/videos/{youtubeId}`   | none       | `204`; adding one that's already there is fine. `400` if the video isn't in our database, `404` if the playlist isn't theirs, `409` if it's full |
| DELETE | `/api/me/playlists/{id}/videos/{youtubeId}`   | none       | `204`. `404` if the playlist isn't theirs                              |

A `playlist` is `{ id, name, watchLater, videos }`, and its `videos` are `{ youtubeId, title, creator }`,
newest-saved first. Names are trimmed and must be 1-50 characters on one line; "Watch later" is
reserved, and names are compared ignoring case ("Math" and "math" are the same). Deleting a playlist
doesn't touch the videos themselves, and a video an admin bans disappears from every playlist.

Rate limits (`429`): loading the list, 600 a minute per IP; the four changes together, 600 a minute
per IP and 120 per account. The Save menu reloads the list after each change, so only the changes
count per account.

## Study notebook API

The Study notebook is a private list of saved videos with a personal note on each, separate from
playlists (a video can be in both). All endpoints need a login (`401` otherwise) and the user
always comes from the session cookie. Each user can keep up to 500 notebook videos. How the
notebook screen behaves is in [frontend.md](frontend.md).

| Method | Path                                  | Body       | Success response                                                       |
|--------|---------------------------------------|------------|------------------------------------------------------------------------|
| GET    | `/api/me/saved-videos`                | none       | `200 { videos }`, newest-saved first                                   |
| POST   | `/api/me/saved-videos/{youtubeId}`    | none       | `204`; saving one that's already there is fine. `404` if the video isn't in our database, `409` if the notebook is full |
| DELETE | `/api/me/saved-videos/{youtubeId}`    | none       | `204`; also deletes that video's note                                  |
| GET    | `/api/me/study-notes`                 | none       | `200 { notes: [{ youtubeId, note, updatedAt }] }`, newest edit first   |
| PUT    | `/api/me/study-notes/{youtubeId}`     | `{ note }` | `200 { note }`; an empty note clears the text. `400` if over 2,000 characters, `404` if the video isn't in their notebook |

Rate limits (`429`): saved videos and notes are counted separately, each 600 loads a minute per IP,
and 600 changes a minute per IP and 120 per account.

### Learning progress

Each notebook video has a status the user sets themselves: `planned` (the default, including for
videos saved before this existed), `in_progress` or `completed`. Playing a video or answering its
quiz doesn't change it. Same login rules as above; code in `backend/.../learning/` and
`frontend/src/components/LearningProgressPanel.tsx`.

- Completed videos are due for review 7 days after completion or the last review
  (`LearningProgressService.REVIEW_INTERVAL_DAYS`). All dates come from the database clock.
- Setting `completed` again keeps the existing dates. Moving back to `planned` or `in_progress`
  clears the completion and review dates.
- `summary` is `{ total, planned, inProgress, completed, dueForReview, completionPercent }` for the
  whole notebook. Each item is `{ progress: { youtubeId, title, creator, status, completedAt,
  reviewedAt, updatedAt }, reviewDueAt, dueForReview }`.
- Removing a video from the notebook deletes its progress.

| Method | Path                                           | Body         | Success response                                                |
|--------|------------------------------------------------|--------------|-----------------------------------------------------------------|
| GET    | `/api/me/learning-progress`                    | none         | `200 { items, summary, reviewIntervalDays }`, due reviews first |
| PUT    | `/api/me/learning-progress/{youtubeId}`        | `{ status }` | `204`; `planned`, `in_progress` or `completed`. `404` if the video isn't in their notebook |
| POST   | `/api/me/learning-progress/{youtubeId}/review` | none         | `204`; `404` unless it's a completed video in their notebook    |
| GET    | `/api/me/learning-progress/export`             | none         | `200` CSV download of the whole plan (`brainfeed-learning-progress.csv`) |

Rate limits (`429`): the list and the export together, 600 a minute per IP; status changes and
reviews together, 600 a minute per IP and 120 per account.

## Study API

A video's summary and quiz. Public like the feed, so guests get them too.

| Method | Path                              | Body | Success response |
|--------|-----------------------------------|------|------------------|
| GET    | `/api/videos/{youtubeId}/study`   | none | `200 { status, summary?, questions?, source? }`. `400` for an invalid id, `404` if the video isn't in our database |
| POST   | `/api/videos/{youtubeId}/study/answers` | `{ question, choice }` | `200 { correct, answerIndex, explanation, signedIn, counted, pointsEarned, streak }`. `400` for a bad id, a question or option that doesn't exist, or anything but whole numbers; `404` if the video has no quiz; `429` past 30 answers a minute per account or 120 per IP |
| GET    | `/api/leaderboard`                | none | `200 { weekStart, week: { top, you }, allTime: { top, you }, hidden }`. `top` is up to 20 `{ rank, username, points, correct, streak }`; `you` is the caller's own row (`rank` null with no points), null for guests. `hidden` is true when the caller turned "Show me on the leaderboard" off (always false for guests). `429` past 30 a minute per IP |
| GET    | `/api/me/leaderboard-visibility`  | none | `200 { showOnLeaderboard }`, true unless you turned it off. `401` for guests, `429` past 600 a minute per IP |
| PUT    | `/api/me/leaderboard-visibility`  | `{ showOnLeaderboard }` | `200 { showOnLeaderboard }`. Must be JSON `true` or `false` (`"false"`, `0` and `null` are a `400`). `401` for guests, `429` past 120 changes a minute per account (600 per IP) |
| PUT    | `/api/me/quiz-reports/{youtubeId}` | `{ reason, details? }` | `200 { updated }`: reports the video's summary and quiz as wrong; `updated` is true when it replaced your earlier report (one per person and video). `reason` is `wrong_answer`, `confusing`, `not_about_video` or `other`; `details` is optional text, cleaned to one line, at most 200 characters (blank counts as none). `400` for anything else, `401` for guests, `404` if the video has no quiz, `429` past 20 reports an hour per account or 60 per IP |

`status` is one of:

- `ready`: `summary` (a string) and `questions` (1-5 of `{ question, options }`, where `options`
  has 4 strings) are included. New quizzes have 3-5 questions (5 asked for; fewer when the
  model's other questions failed the checks), and `question` in `answers` is 0-4. A quiz written
  before quizzes had 5 questions comes back with its 1-2 questions while 3 more are written in the
  background, under the same limits as the feed prefetch; the next request gets all of them, with
  the old ones still first, so an answer already given keeps meaning the same question.
  The right answer and explanation only come back from `answers`.
  `source` is `"transcript"` when the model read the video's captions and `"description"` when it
  only had the YouTube description (also for quizzes written before transcripts).
- `pending`: it's being written. The first request for a video starts this. Ask again in a few seconds.
- `busy`: 20 videos are already waiting. Ask again in a minute.
- `unavailable`: Ollama is off or down, the daily limit is used up, or the model failed on this
  video recently.

All of it was written by the LLM, so the frontend shows it as plain text only.

### How scoring works

- Answers are checked in the backend against the saved quiz (`StudyController`), never in the
  browser, so the answer key isn't in the page before you answer.
- Only your **first** answer to each question counts. A right first answer is worth 10 points
  (`QuizAttemptRepository.POINTS_PER_CORRECT_ANSWER`); a wrong one is worth 0 and can't be fixed by
  retaking. Retakes still say whether you were right. A unique constraint in `quiz_attempts`
  (`R__schema.sql`) enforces this, even for answers sent at the same moment.
- Guests can check answers but earn nothing and nothing is saved.
- **Streak:** days in a row (UTC) with at least one right first answer. Answering again the same
  day keeps it, the next day adds one, and missing a day starts it over. The board shows 0 once a
  day has been missed.
- **This week** is from Monday 00:00 UTC; **all time** is everything.
- **Ranks** use standard competition ranking: equal points share a rank and the next one skips
  (1, 2, 2, 4), listed by username within a tie. Only people with points are ranked, and banned
  users are left out.
- **Hiding from the board:** "Show me on the leaderboard" (Account page) is on by default. Turned
  off, you're left out of everyone else's board the same way banned users are, so nobody else's
  rank changes. You still see your own place: your own board ranks you as if you were shown (you
  can even see yourself in the top 20), and `hidden` is true so the page can say only you see it.
- **Banned videos:** banning a video deletes its quiz, but the points people already earned on it
  stay (they answered in good faith). Their answers are detached from the video, so if it's ever
  unbanned and gets a new quiz, those new questions can be answered again.
- **Rewritten quizzes:** when an admin rewrites a reported quiz, the same happens: points stay,
  the answers detach (and leave "Review what you missed"), and the new quiz can be answered and
  scored once more.
- The board shows usernames only, never emails, ids or IPs. Deleting an account deletes its scores.

## Missed questions API

"Review what you missed": the quiz questions you got wrong on your first answer, grouped by topic,
to try again (`review/MissedQuestionController`), on the Review tab and in the feed's Review cards.
All three endpoints need a login (`401` otherwise) and the user always comes from the session
cookie. Retries are checked on the server like first answers, but they **never earn points** and
never change `quiz_attempts`, streaks or the leaderboard. A right retry clears the question for
good; a wrong one leaves it on the list and pushes its next review back (below).

| Method | Path | Body | Success response |
|--------|------|------|------------------|
| GET    | `/api/me/missed-questions` | none | `200 { total, topics: [{ topicId, topic, subject, questions: [{ youtubeId, videoTitle, creator, questionIndex, question, options, yourChoice, missedAt }] }] }`. `subject` is the parent subject's name, or null when the topic is a subject itself. Topics are ordered by their newest miss, questions newest first. At most the 200 newest misses; `total` counts what's returned. Never includes the answer or explanation. `429` past 600 a minute per IP |
| GET    | `/api/me/review/due?limit=1-20` | none | `200 { questions: [{ youtubeId, videoTitle, creator, questionIndex, question, options, yourChoice, missedAt, misses }] }`: up to `limit` (default 5) missed questions due now, for the feed's Review cards. `misses` counts wrong retries so far. Oldest due first, but one per video before a second from the same video. Never includes the answer or explanation. `400` for a limit that isn't a whole number 1-20; `429` past 600 a minute per IP |
| POST   | `/api/me/missed-questions/{youtubeId}/answers` | `{ question, choice }` | `200 { correct, answerIndex, explanation, cleared, dueAt }` (`cleared` equals `correct`; `dueAt` is when a wrongly retried question is due again, null once cleared). `400` for a bad id or anything but whole numbers 0-4 / 0-3 (unknown fields too); `404` if that question isn't on your list right now (never missed, already cleared, someone else's, or the quiz is gone, all with the same message); `429` past 30 retries a minute per account or 120 per IP |

Misses are read straight from `quiz_attempts`; only the clears are stored, in
`missed_question_clears`. When several right retries for one question arrive at once, one gets
`200` and the rest `404`, which is why the Review tab allows one retry at a time.

**Spacing (`review/ReviewSchedule`).** A miss is first due 10 minutes after the wrong first
answer, so the feed doesn't ask again straight away. Each wrong retry, from a Review card or the
Review tab (one code path, `MissedQuestionRepository.retry`), adds one to its count in
`missed_question_schedule` and makes it due again 1 day later, then 3 days, then every 7 days.
A right retry clears it and deletes that row. The Review tab still lists every uncleared miss and
lets you retry any of them; only the feed waits for `dueAt`. Parallel wrong retries each count
once (the upsert holds the row until its transaction ends). The times come from the database's
clock, never the request.

## Topic mastery API

Earned levels per topic, from 1 to 5, and the checkpoints between them (`mastery/`). All three
endpoints need a login (`401` otherwise) and always act on the user from the session cookie; times
come from the server's clock.

**The rules** (`MasteryRules`, with matching `CHECK`s in `R__schema.sql`):

- A topic is the one a video belongs to (`videos.topic_id`), so a subject like Math has its own
  level only when videos sit directly in it. Subjects aren't levelled from their sub-subjects;
  the overview just counts how many of them are at level 2 or higher.
- **Level 1** comes with your first right first answer in a topic. It isn't stored; it's read from
  `quiz_attempts`.
- From level L (1-4), the checkpoint for L+1 **unlocks** once you have 3 x L right first answers in
  the topic since reaching level L, and right answers in at least L+1 different videos of the topic
  (counted all time). Retries in "Review what you missed" don't count; they never touch
  `quiz_attempts`.
- A **checkpoint** is 5 questions drawn by the server only from the quizzes of videos in that topic
  you've already answered at least one question of: first your misses that aren't cleared yet,
  then the questions you answered longest ago, then questions of those videos you haven't
  answered; spread across videos (no video gets a second question before every video has one). It
  needs 5 questions from at least 2 videos, otherwise it says to watch one more video.
- **Pass** with at most one wrong (4 of 5): the level goes up and the count toward the next one
  starts again. **Fail**: the level stays and that topic's checkpoint can't be started for an hour.
- One checkpoint is open at a time, for 30 minutes. Starting the same topic again picks it up where
  you left off. When the time runs out, questions you didn't answer count as wrong; if you answered
  none, it just closes (no wait).
- If a quiz is rewritten or its video banned mid-checkpoint, its questions are taken out and the
  checkpoint is graded on what's left (still at most one wrong). If every question is taken out it
  ends with no result either way.
- At most 10 checkpoint starts per account in any 24 hours (picking up the open one doesn't count).
- **Needs practice**: no right first answer and no pass in a topic for 21 days. The level is kept.
- **Checkpoints never score.** Their answers aren't written to `quiz_attempts`, so points,
  streaks, the leaderboard and "Review what you missed" don't change.
- If a quiz is deleted, the answers to it detach from their video (see "How scoring works"), so
  they stop counting toward that topic's next checkpoint; levels already reached stay.

| Method | Path | Body | Success response |
|--------|------|------|------------------|
| GET    | `/api/me/mastery` | none | `200 { maxLevel, summary: { topics, atLevelTwo, ready, needsPractice }, openCheckpoint, subjects }`. `subjects` are in name order: `{ subjectId, subject, own, topics, topicsAtLevelTwo }`, where `own` is the subject's own entry (or null) and `topics` its sub-subjects in catalog order (a third-level topic like CISSP is listed under its top subject with `parent` set). Each topic is `{ topicId, topic, parent, level, nextLevel, rightAnswers, rightNeeded, videos, videosNeeded, status, hint, retryAt, needsPractice, lastPracticed }`; `status` is `ready`, `open`, `locked`, `needs_videos`, `cooldown` or `top`, `hint` one plain sentence about it, `nextLevel` null at level 5, `retryAt` set while a failed checkpoint's hour runs. `openCheckpoint` is `{ id, topicId, topic, toLevel, expiresAt }` or null. Only topics with a level are listed. `429` past 600 a minute per IP |
| POST   | `/api/me/mastery/topics/{topicId}/checkpoint` | none | `200 { resumed, checkpoint: { id, topicId, topic, fromLevel, toLevel, expiresAt, passMark, questions } }`. Starts the topic's next checkpoint, or returns the open one for this topic (`resumed: true`). `questions` are `{ position, youtubeId, videoTitle, question, options, answer }`, where `answer` is null until answered and then `{ choice, correct, answerIndex, explanation }`; unanswered questions never include the right option. `400` for an id that isn't a whole number from 1 up; `404` if you have no level in that topic; `409` with a message saying why when it can't start now (locked, waiting after a fail, top level, too few questions, or another topic's checkpoint is open); `429` past 10 starts in 24 hours, or 30 requests a minute per account (120 per IP) |
| POST   | `/api/me/mastery/checkpoints/{checkpointId}/answers` | `{ question, choice }` | `200 { dropped, correct, answerIndex, explanation, total, answered, right, finished, result, level }`. `question` is the `position` (0-4), `choice` 0-3, both JSON whole numbers. `dropped` is true when that question's quiz was replaced (then `correct`, `answerIndex` and `explanation` are null); `total` is how many questions are still in it. Once the last one is answered `finished` is true and `result` is `passed`, `failed` or `void`; `level` is the topic's level after this answer. `400` for a bad id or body (strings, decimals, out of range, unknown fields); `404` if the checkpoint isn't yours, doesn't exist, is finished or ran out of time (one message for all); `409` if that question is already answered; `429` past 30 answers a minute per account or 120 per IP |

Starts and answers each run in one transaction that locks the user's row, so a double click can't
open two checkpoints or answer a question twice; a partial unique index (one open checkpoint per
user) backs that up. Topic names, questions and video titles are shown as plain text only.

## Flashcards API

Flashcards about the topics a feed is built from, written by the LLM from the Quick reads
(`flashcards/`), and each signed-in user's own deck. Sets are written in the background by
`FlashcardWriter` (one per Quick read, shared by everyone), never on request, so the feed route
only reads what's there. It's public like `/api/readings`, so guests can flip cards; saving and
reviewing need a login. How the cards are written is in [ai-features.md](ai-features.md#flashcards).

| Method | Path | Body | Success response |
|--------|------|------|------------------|
| GET    | `/api/flashcards?topics=1,2&seed=&page=&limit=` | none | `200 { signedIn, cards }`: cards about these topics and their sub-topics (the same topics as `/api/readings`), shuffled in an order fixed by `seed`, `limit` per page (1-40, default 40), `page` 0-20 (default 0). Each card is listed once, so pages never repeat one. A card is `{ id, front, back, topicId, topicName, source, sourceName, license, licenseUrl, title, url, image, saved }`: the Quick read it was written from (`title`, `url` on the source's site, its license, and its `image` in the same shape as `/api/readings`, or null) and `saved`, true when it's already in the signed-in caller's own deck (always false for guests). Only cards from current sets of readings the feed would show (nothing hidden, no typed topic waiting for its AI review). `400` for the same topic and seed mistakes as the feed, or a page or limit out of range; `429` past 600 a minute per IP |
| GET    | `/api/me/flashcards` | none | `200 { total, due, max, boxes, nextDueAt, cards }`: the caller's deck, soonest due first. `cards` are `{ id, front, back, box, dueAt, due, title, topicName, source, sourceName, readingId }` (`title` is the Quick read's title when the cards were written); `boxes` counts cards in boxes 1-5; `nextDueAt` is the soonest card that isn't due yet, or null; `max` is 500. `due` is worked out with the server's clock. `401` for guests, `429` past 600 a minute per IP |
| POST   | `/api/me/flashcards` | `{ cardIds }` | `200 { added, total }`: adds 1-10 cards to box 1, due now. Cards already in the deck are left as they are, and ids that aren't cards are skipped. `400` unless `cardIds` is a list of 1-10 positive whole JSON numbers (unknown fields too); `404` if none of the ids is a card any more (an admin had the set written again); `409` if the deck would go past 500 cards (nothing is added); `401` for guests; `429` past 120 changes a minute per account (600 per IP) |
| POST   | `/api/me/flashcards/{cardId}/review` | `{ result }` | `200 { box, dueAt }`. `result` is `"got_it"` (up one box, at most 5) or `"still_learning"` (back to box 1); the card is next due the new box's interval from now: 1, 2, 4, 8 or 16 days. `400` for a bad id or any other `result`; `404` if the card isn't in your deck; `409` if it isn't due yet (nothing changes); `401`, `429` as above |
| DELETE | `/api/me/flashcards/{cardId}` | none | `204`; takes the card out of your deck. `404` if it wasn't there; `400`, `401`, `429` as above |

There are no per-video or per-reading flashcard routes any more (`/api/videos/{id}/flashcards` and
`/api/readings/{id}/flashcards` are `404`). Every front and back was written by the LLM, so the
frontend shows it as plain text only, and drops a card whose link or license isn't one the backend
builds. The schedule is only ever set by the server (`flashcards/Leitner`); a request can't name a
box or a date. A deck is private: every query is scoped to the session's user, and someone else's
card id is a `404` like a missing one. Deleting the account deletes the deck.

## Topic finder API

The "Type a topic" box on the interests page. Needs a login (`401` otherwise). Nothing here waits
on the LLM.

| Method | Path             | Body                   | Success response |
|--------|------------------|------------------------|------------------|
| POST   | `/api/me/topics` | `{ name, asTyped? }`   | `201 { topic, created: true, similar: false }` when it was just added, `200 { topic, created: false, similar }` when we had it. Either way the user now follows it. `400` for a name that breaks the rules below. `409` if the name is blocked (denylist, or removed by an admin or the AI review), the catalog is full, or the user follows 200 topics already. `429` past 60 requests an hour per account (120 per IP), 10 new topics a day per account, or 200 a day overall |

`topic` is `{ id, name, parentId, ai, waiting }`. A new topic comes back with `waiting: true`: only
the people who follow it see it until the AI review passes it. How a name is looked up (`TopicMatcher`): the same name
ignoring case, spacing and punctuation ("Pre Algebra" is Pre-Algebra), then singular or plural
("black hole"), then a small typo (an edit distance of 1 for 5-8 characters, 2 from 9 on, none for
4 or fewer; the first letter and any digits must match, so "Algebra 3" is never Algebra 2). A topic
still waiting for its review only matches the same name or its plural, never a typo, so nobody is
shown a name they didn't type before it's been checked. A typo
match comes back with `similar: true`; send the same name with `asTyped: true` to skip typo
matching and add it as typed. A new topic goes under a quick guess (`SubjectGuesser`): a subject
or one of its seeded sub-subjects, or under **Explore** (seeded in `R__schema.sql`). Its videos are fetched right
away (see [architecture.md](architecture.md#youtube-quota)), and it's queued for the AI review,
which may move it, give it a better YouTube search, or remove it and block its name (see
[ai-features.md](ai-features.md#typed-topics-and-the-ai-review)).

Names are cleaned (Unicode NFKC, invisible characters removed, spaces collapsed, lowercase words
title-cased, so "black holes" becomes "Black Holes" and "AP biology" becomes "AP Biology") and
must then be 1-3 words and 2-40 characters of letters, digits, spaces and `& + ' - . #`, start
with a letter or digit, and have at least one letter. They're unique ignoring case. There can be
at most 40 subjects and 2,000 topics. Topics users added that nobody follows aren't refreshed from
YouTube, so they can't use up the quota.

## Admin API

Every `/api/admin/` endpoint (the CSV export too) answers `401` if not logged in, `403 { error:
"Admins only." }` if the user isn't an admin, and `403 { error: "Turn on two-step verification on
the Account page to use the admin tools." }` for an admin without two-step verification. Both
refusals are written to the security log as `admin_access` (`AdminController.checkAccess`).

| Method | Path                                    | Body / query      | Success response                                                     |
|--------|-----------------------------------------|-------------------|----------------------------------------------------------------------|
| GET    | `/api/admin/stats`                      | none              | `200 { users, bannedUsers, admins, videos, bannedVideos }`           |
| GET    | `/api/admin/users`                      | `?q=text&status=` | `200 { users }`, up to 50 matching username, email or IP address, newest first. `status`: `all` (default), `active` (not banned, not admin), `banned` or `admin` |
| PUT    | `/api/admin/users/{id}/ban`             | `{ reason }`      | `204`; bans and logs them out everywhere. `400` for yourself or an admin |
| DELETE | `/api/admin/users/{id}/ban`             | none              | `204`; `404` if they weren't banned                                  |
| GET    | `/api/admin/videos`                     | `?q=text&topic=`  | `200 { videos }`, up to 50 matching title, channel or id. `topic` (a topic id, optional) keeps that topic's videos, and a subject's id keeps its sub-topics' too |
| GET    | `/api/admin/banned-videos`              | none              | `200 { videos }`, the 200 newest bans                                |
| PUT    | `/api/admin/banned-videos/{youtubeId}`  | `{ reason }`      | `204`; removes it from the feed and everyone's liked lists for good  |
| DELETE | `/api/admin/banned-videos/{youtubeId}`  | none              | `204`; it comes back the next time its topic is refreshed            |
| GET    | `/api/admin/actions`                    | `?action=&q=text` | `200 { actions }`, the 50 most recent matching admin actions (bans, unbans, topic removals and approvals, quiz rewrites and dismissals, Quick read refreshes, hides and unhides, flashcard rewrites), with the admin's IP. Removals by the AI review have no admin or IP and show the admin as `AI review`. `action` is one action name (below) or `all` (default); `q` matches the admin (including `AI review`), target or reason |
| GET    | `/api/admin/actions/export`             | none              | `200` CSV file download (`brainfeed-audit-log-YYYY-MM-DD.csv`) of up to 10,000 actions, newest first. Built in a temp file first (`export/ExportController`), cells starting with `= + - @` are prefixed with `'` so Excel won't run them |
| GET    | `/api/admin/security-log`               | `?limit=100`      | `200 { events }`, newest first from `logs/security.log`: `{ time, event, outcome, user, ip, detail }`. `limit` is plain digits from 1 (default 100), and anything above 500 means 500, however long; anything else (`abc`, `0`, `1.5`, `-1`) is a `400` |
| GET    | `/api/admin/topics`                     | none              | `200 { topics }`, up to 200 AI-added topics: `{ id, name, subject, addedBy, createdAt, picks, status }`. `status` is `held` (the AI review couldn't clear it), `waiting` (not reviewed yet) or `listed` (everyone sees it); held, then waiting, come first, then the rest newest first |
| DELETE | `/api/admin/topics/{id}`                | `{ reason }`      | `204`; removes an AI-added topic (a subject takes its topics with it), its videos, and blocks the name. `404` for seeded topics |
| POST   | `/api/admin/topics/{id}/approve`        | none              | `204`; lets everyone see a `held` or `waiting` topic. It counts as reviewed, so the AI review won't run on it afterwards. Logged as `approve_topic`. `404` if there's no AI-added topic with that id or everyone already sees it |
| GET    | `/api/admin/quiz-reports`               | none              | `200 { quizzes }`, up to 50 reported videos, most reports first: `{ youtubeId, title, reports, lastReportedAt, reasons: { wrongAnswer, confusing, notAboutVideo, other }, details, summary, questions, source, writtenAt }`. `questions` include `answerIndex` and `explanation`; `details` is the newest 5 things reporters typed. Reporters aren't named |
| POST   | `/api/admin/quiz-reports/{youtubeId}/rewrite` | `{ reason }` | `204`; deletes the summary and quiz and its reports, so it's written again the next time someone opens the video. Points stay (see "How scoring works"). `404` if the video has no quiz |
| DELETE | `/api/admin/quiz-reports/{youtubeId}`   | `{ reason }`      | `204`; clears the video's reports and keeps its quiz. `404` if it has none |
| GET    | `/api/admin/readings`                   | `?q=topic&status=&source=` | `200 { readings }`, up to 50 rows, one per topic and source, for topics whose name matches: hidden first, then by topic and source. `{ topicId, topic, subject, source, sourceName, readingId, title, extract, url, fetchedAt, hidden, topicHidden, refreshRequested }`. `title`, `extract` and `url` are null when nothing fits; `readingId` is null with no stored row; `hidden` is true when readers can't see it (this reading hidden, or the whole topic, which `topicHidden` says). `status`: `all` (default: stored readings plus every source of a topic hidden as a whole), `shown`, `hidden`, `refresh` (refresh asked for) or `missing` (not hidden, nothing found or never looked up by that source, which `all` leaves out). `source`: `all` (default), `wikipedia`, `wikibooks`, `wikiversity`, `arxiv` or `openalex`; anything else is a `400` |
| POST   | `/api/admin/readings/{topicId}/refresh` | `?source=` (optional) | `204`; that source's reading (every stored reading of the topic without `source`) is looked up again on `ReadingRefresher`'s next run (within about 10 minutes), never from the request. `404` if there's no stored reading yet |
| PUT    | `/api/admin/readings/{topicId}/hidden`  | `?source=` (optional), `{ reason }` | `204`; with `source`, that one reading isn't shown until it's unhidden, even after refreshes (`404` if there's no stored reading from that source). Without it, every Quick read of the topic is hidden (`404` for an unknown topic) |
| DELETE | `/api/admin/readings/{topicId}/hidden`  | `?source=` (optional) | `204`; shows it again: that source's reading, or without `source` the whole topic (a reading hidden on its own stays hidden). `404` if it wasn't hidden that way |
| GET    | `/api/admin/flashcards`                 | `?q=title`        | `200 { sets }`, the 50 newest flashcard sets whose title matches, each `{ id, readingId, title, topic, sourceName, model, createdAt, savedBy, cards: [{ id, front, back }] }`. `savedBy` counts the people with any of its cards in their deck |
| POST   | `/api/admin/flashcards/{setId}/rewrite` | `{ reason }`      | `204`; deletes the set, and everyone's saved copies of its cards, so the background writer writes it again on one of its next runs. Logged as `rewrite_flashcards` with the title and set id. `400` for a bad id or reason, `404` if there's no such set |

A user in `users` is `{ id, username, email, createdAt, admin, bannedAt, banReason, signupIp,
lastLoginIp, lastLoginAt }`. The IPs can be `null` (an account that never logged in has no login
IP), and they're never included in any non-admin response. A reason (1-200 characters, one line) is
required for every ban, topic removal, quiz rewrite, report dismissal, Quick read hide and flashcard rewrite. Banning a video works for any YouTube id, even one the feed hasn't fetched
yet.

**List filters.** The filters above run in the database, so they apply to every row, not just the
50 that come back. Each is a fixed list of values (or a topic id) and is never put into the SQL
text. Missing or empty means no filter, so plain `GET`s work as before. Anything else is a `400`:

| Parameter | Allowed | `400 { error }` |
|---|---|---|
| `users?status=` | `all`, `active`, `banned`, `admin` | `"Status must be all, active, banned or admin."` |
| `readings?status=` | `all`, `shown`, `hidden`, `refresh`, `missing` | `"Status must be all, shown, hidden, refresh or missing."` |
| `videos?topic=` | a topic id from 1 to 2147483647 (spaces around it are ignored; an id with no topic finds nothing) | `"Topic must be a topic id (a whole number from 1 up)."` |
| `actions?action=` | `all`, `ban_user`, `unban_user`, `ban_video`, `unban_video`, `remove_topic`, `approve_topic`, `rewrite_quiz`, `dismiss_quiz_reports`, `refresh_reading`, `hide_reading`, `unhide_reading`, `rewrite_flashcards` | `"Unknown action."` |
| `q` (all four, and `flashcards?q=`) | up to 100 characters; `%`, `_` and `\` are searched for as plain text | `"Search is too long."` |

Values are case-sensitive (`banned`, not `Banned`). The CSV export (`/api/admin/actions/export`)
takes no filters and always has every action.

There is no endpoint that makes someone an admin; see "Admin accounts" in the [README](../README.md#admin-accounts).
