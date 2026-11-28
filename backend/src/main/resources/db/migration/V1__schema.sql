-- BrainFeed database schema: the baseline every database starts from.
--
-- This replaced the 16 original migrations on 2026-11-28 and builds the same database they did.
-- Flyway runs it on backend startup (see Database.migrate). Never edit it once it's merged:
-- Flyway checksums applied files and refuses to start if one changes. Put schema changes in a new
-- V2__description.sql, V3__..., and so on.
--
-- Defense in depth: many CHECKs below repeat the backend's own validation, so the database still
-- refuses bad data if a future code path forgets to validate.


-- =================================================================================================
-- Users and sessions
-- =================================================================================================

-- There's deliberately no endpoint that makes someone an admin, so a bug or a stolen session can't
-- be used to grant it. Admins are made by hand in the database (see "Admin accounts" in the README).
-- A banned user can't log in, and banning ends all of their sessions (AdminRepository.banUser).
CREATE TABLE users (
    id            BIGSERIAL   PRIMARY KEY,
    email         TEXT        NOT NULL,
    username      TEXT        NOT NULL,
    password_hash TEXT        NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    is_admin      BOOLEAN     NOT NULL DEFAULT false,
    banned_at     TIMESTAMPTZ,
    ban_reason    TEXT        CHECK (char_length(ban_reason) <= 200),
    -- IP addresses are personal data, so they're only ever shown to admins (never in /api/auth/me
    -- or any other user-facing response). INET rejects anything that isn't an IP address.
    signup_ip     INET,
    last_login_ip INET,
    last_login_at TIMESTAMPTZ,

    -- These patterns must match AuthController.java and frontend/src/validation.ts. If you change a
    -- rule, change all three (here via a new migration).
    CONSTRAINT users_email_format
        CHECK (char_length(email) <= 254 AND email = lower(email) AND email ~ '^[a-z0-9._%+-]+@[a-z0-9.-]+\.[a-z]{2,}$'),
    CONSTRAINT users_username_format
        CHECK (username ~ '^[A-Za-z0-9_]{3,30}$'),
    -- Only Argon2id hashes (PHC format) may be stored, never a plaintext password.
    CONSTRAINT users_password_is_argon2id
        CHECK (password_hash ~ '^\$argon2id\$v=19\$m=[0-9]+,t=[0-9]+,p=[0-9]+\$[A-Za-z0-9+/]{22,}\$[A-Za-z0-9+/]{43,}$'),
    -- Admins can't be banned (so nobody can lock every admin out); take admin away first.
    CONSTRAINT users_admin_not_banned CHECK (NOT (is_admin AND banned_at IS NOT NULL)),
    CONSTRAINT users_ban_has_reason   CHECK ((banned_at IS NULL) = (ban_reason IS NULL))
);

-- Emails are stored lowercased by the app; usernames keep their casing but must be unique ignoring
-- case ("Alice" and "alice" can't both exist). UserRepository.create looks for the name
-- users_username_key in duplicate-key errors, so rename both together.
CREATE UNIQUE INDEX users_email_key    ON users (email);
CREATE UNIQUE INDEX users_username_key ON users (lower(username));

-- Server-side login sessions (see SessionRepository). Only a SHA-256 hash of the cookie token is
-- stored, so a leaked database can't be used to hijack sessions. A session is valid while
-- expires_at is in the future AND last_seen_at is within the idle timeout.
CREATE TABLE sessions (
    -- only SHA-256 hex digests, never a raw session token
    token_hash   TEXT        PRIMARY KEY CONSTRAINT sessions_token_is_sha256 CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    user_id      BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at   TIMESTAMPTZ NOT NULL
);

CREATE INDEX sessions_user_id_idx    ON sessions (user_id);
CREATE INDEX sessions_expires_at_idx ON sessions (expires_at);


-- =================================================================================================
-- Topics and interests
-- =================================================================================================

-- A topic with no parent_id is a subject (Math); one with a parent is a sub-subject (Algebra 2).
-- Picking a subject gets you videos from it and all of its sub-subjects. Only two levels: the feed
-- doesn't look further down, so never give a sub-subject its own children.
--
-- search_query is what FeedRefresher searches YouTube for; it's never sent to the browser.
CREATE TABLE topics (
    id                SERIAL      PRIMARY KEY,
    -- unique across all topics, since names are shown on their own in the picker
    name              TEXT        NOT NULL UNIQUE CHECK (char_length(name) BETWEEN 1 AND 50),
    search_query      TEXT        NOT NULL CHECK (char_length(search_query) BETWEEN 1 AND 100),
    -- When videos were last fetched; NULL means never. Each search costs 100 of the 10,000 daily
    -- YouTube API units, so topics are refreshed at most once a day.
    videos_fetched_at TIMESTAMPTZ,
    parent_id         INT         REFERENCES topics (id) ON DELETE CASCADE,
    -- 'seeded' came from a migration, 'ai' was suggested by the LLM and added by a user
    source            TEXT        NOT NULL DEFAULT 'seeded' CHECK (source IN ('seeded', 'ai')),
    -- who added it. Only admins see this. Set to NULL if that account is deleted.
    created_by        BIGINT      REFERENCES users (id) ON DELETE SET NULL,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- When the LLM reviewed an AI-made topic (topics/TopicReviewer). NULL means it's still waiting,
    -- so a restart picks it up again instead of skipping its moderation check.
    reviewed_at       TIMESTAMPTZ,

    CONSTRAINT topics_not_own_parent   CHECK (parent_id <> id),
    -- AI-made names are shown to everyone, so no control characters (they could fake line breaks)
    CONSTRAINT topics_name_no_control  CHECK (name !~ '[[:cntrl:]]'),
    CONSTRAINT topics_query_no_control CHECK (search_query !~ '[[:cntrl:]]')
);

CREATE INDEX topics_parent_id_idx ON topics (parent_id);

-- The seeded catalog. Ids are written out so every database gets the same ones. To add a seeded
-- topic, insert it in a new migration.
INSERT INTO topics (id, name, search_query) VALUES
    (1,  'Programming',   'programming explained'),
    (2,  'Math',          'math explained'),
    (3,  'Physics',       'physics explained'),
    (4,  'Chemistry',     'chemistry explained'),
    (5,  'Biology',       'biology explained'),
    (6,  'Space',         'astronomy space explained'),
    (7,  'History',       'history explained'),
    (8,  'Economics',     'economics explained'),
    (9,  'Psychology',    'psychology explained'),
    (10, 'Geography',     'geography explained'),
    (11, 'Earth Science', 'earth science explained'),
    (12, 'English',       'english language arts explained'),
    (13, 'Languages',     'learn a language basics'),
    (14, 'Art',           'art lesson explained'),
    (15, 'Music',         'music lesson explained'),
    (16, 'Health',        'health science explained'),
    (17, 'Philosophy',    'philosophy explained'),
    (18, 'Government',    'government and civics explained'),
    (19, 'Engineering',   'engineering explained'),
    (20, 'Business',      'business basics explained');

-- Sub-subjects in learning order (Algebra 1 before Algebra 2): the topic list shows them in id order.
INSERT INTO topics (id, parent_id, name, search_query)
SELECT sub.id, subject.id, sub.name, sub.search_query
FROM (VALUES
    (21,  'Math',          'Arithmetic',                     'arithmetic explained'),
    (22,  'Math',          'Pre-Algebra',                    'pre-algebra explained'),
    (23,  'Math',          'Algebra 1',                      'algebra 1 explained'),
    (24,  'Math',          'Geometry',                       'geometry math explained'),
    (25,  'Math',          'Algebra 2',                      'algebra 2 explained'),
    (26,  'Math',          'Trigonometry',                   'trigonometry explained'),
    (27,  'Math',          'Precalculus',                    'precalculus explained'),
    (28,  'Math',          'Calculus',                       'calculus explained'),
    (29,  'Math',          'Statistics',                     'statistics explained'),
    (30,  'Math',          'Linear Algebra',                 'linear algebra explained'),

    (31,  'Programming',   'Python',                         'python programming explained'),
    (32,  'Programming',   'JavaScript',                     'javascript programming explained'),
    (33,  'Programming',   'Java',                           'java programming explained'),
    (34,  'Programming',   'Web Development',                'web development explained'),
    (35,  'Programming',   'Data Structures and Algorithms', 'data structures and algorithms explained'),
    (36,  'Programming',   'Databases',                      'databases sql explained'),
    (37,  'Programming',   'Cybersecurity',                  'cybersecurity explained'),
    (38,  'Programming',   'Machine Learning',               'machine learning explained'),

    (39,  'Physics',       'Mechanics',                      'classical mechanics physics explained'),
    (40,  'Physics',       'Waves and Sound',                'waves and sound physics explained'),
    (41,  'Physics',       'Electricity and Magnetism',      'electricity and magnetism explained'),
    (42,  'Physics',       'Thermodynamics',                 'thermodynamics explained'),
    (43,  'Physics',       'Relativity',                     'relativity physics explained'),
    (44,  'Physics',       'Quantum Physics',                'quantum physics explained'),

    (45,  'Chemistry',     'Atoms and the Periodic Table',   'atoms periodic table explained'),
    (46,  'Chemistry',     'Chemical Reactions',             'chemical reactions explained'),
    (47,  'Chemistry',     'Acids and Bases',                'acids and bases chemistry explained'),
    (48,  'Chemistry',     'Organic Chemistry',              'organic chemistry explained'),
    (49,  'Chemistry',     'Biochemistry',                   'biochemistry explained'),

    (50,  'Biology',       'Cell Biology',                   'cell biology explained'),
    (51,  'Biology',       'Genetics',                       'genetics explained'),
    (52,  'Biology',       'Evolution',                      'evolution biology explained'),
    (53,  'Biology',       'Human Anatomy',                  'human anatomy explained'),
    (54,  'Biology',       'Microbiology',                   'microbiology explained'),
    (55,  'Biology',       'Ecology',                        'ecology explained'),

    (56,  'Space',         'Solar System',                   'solar system explained'),
    (57,  'Space',         'Stars and Galaxies',             'stars and galaxies explained'),
    (58,  'Space',         'Cosmology',                      'cosmology universe explained'),
    (59,  'Space',         'Space Exploration',              'space exploration explained'),

    (60,  'History',       'Ancient History',                'ancient history explained'),
    (61,  'History',       'Medieval History',               'medieval history explained'),
    (62,  'History',       'US History',                     'us history explained'),
    (63,  'History',       'World War I',                    'world war 1 explained'),
    (64,  'History',       'World War II',                   'world war 2 explained'),
    (65,  'History',       'Modern History',                 'modern history explained'),

    (66,  'Economics',     'Microeconomics',                 'microeconomics explained'),
    (67,  'Economics',     'Macroeconomics',                 'macroeconomics explained'),
    (68,  'Economics',     'Personal Finance',               'personal finance explained'),
    (69,  'Economics',     'Investing',                      'investing basics explained'),

    (70,  'Psychology',    'Cognitive Psychology',           'cognitive psychology explained'),
    (71,  'Psychology',    'Developmental Psychology',       'developmental psychology explained'),
    (72,  'Psychology',    'Social Psychology',              'social psychology explained'),
    (73,  'Psychology',    'Mental Health',                  'mental health explained'),

    (74,  'Geography',     'Physical Geography',             'physical geography explained'),
    (75,  'Geography',     'Human Geography',                'human geography explained'),
    (76,  'Geography',     'World Cultures',                 'world cultures explained'),

    (77,  'Earth Science', 'Geology',                        'geology explained'),
    (78,  'Earth Science', 'Weather and Climate',            'weather and climate explained'),
    (79,  'Earth Science', 'Oceans',                         'oceanography explained'),
    (80,  'Earth Science', 'Natural Disasters',              'natural disasters explained'),

    (81,  'English',       'Grammar',                        'english grammar explained'),
    (82,  'English',       'Vocabulary',                     'english vocabulary explained'),
    (83,  'English',       'Writing',                        'how to write essays explained'),
    (84,  'English',       'Literature',                     'literature analysis explained'),
    (85,  'English',       'Poetry',                         'poetry explained'),

    (86,  'Languages',     'Spanish',                        'learn spanish basics'),
    (87,  'Languages',     'French',                         'learn french basics'),
    (88,  'Languages',     'German',                         'learn german basics'),
    (89,  'Languages',     'Japanese',                       'learn japanese basics'),
    (90,  'Languages',     'Mandarin Chinese',               'learn mandarin chinese basics'),
    (91,  'Languages',     'American Sign Language',         'learn american sign language basics'),

    (92,  'Art',           'Drawing',                        'drawing lesson explained'),
    (93,  'Art',           'Painting',                       'painting lesson explained'),
    (94,  'Art',           'Art History',                    'art history explained'),
    (95,  'Art',           'Photography',                    'photography basics explained'),
    (96,  'Art',           'Graphic Design',                 'graphic design explained'),

    (97,  'Music',         'Music Theory',                   'music theory explained'),
    (98,  'Music',         'Piano',                          'piano lesson basics'),
    (99,  'Music',         'Guitar',                         'guitar lesson basics'),
    (100, 'Music',         'Music History',                  'music history explained'),

    (101, 'Health',        'Nutrition',                      'nutrition explained'),
    (102, 'Health',        'Fitness',                        'exercise science explained'),
    (103, 'Health',        'Sleep',                          'sleep science explained'),
    (104, 'Health',        'First Aid',                      'first aid explained'),

    (105, 'Philosophy',    'Logic',                          'logic philosophy explained'),
    (106, 'Philosophy',    'Ethics',                         'ethics philosophy explained'),
    (107, 'Philosophy',    'Ancient Philosophy',             'ancient philosophy explained'),
    (108, 'Philosophy',    'Modern Philosophy',              'modern philosophy explained'),

    (109, 'Government',    'Civics',                         'civics explained'),
    (110, 'Government',    'US Government',                  'us government explained'),
    (111, 'Government',    'Law',                            'law explained'),
    (112, 'Government',    'International Relations',        'international relations explained'),

    (113, 'Engineering',   'Mechanical Engineering',         'mechanical engineering explained'),
    (114, 'Engineering',   'Electrical Engineering',         'electrical engineering explained'),
    (115, 'Engineering',   'Civil Engineering',              'civil engineering explained'),
    (116, 'Engineering',   'Robotics',                       'robotics explained'),

    (117, 'Business',      'Entrepreneurship',               'entrepreneurship explained'),
    (118, 'Business',      'Marketing',                      'marketing explained'),
    (119, 'Business',      'Accounting',                     'accounting basics explained'),
    (120, 'Business',      'Management',                     'management explained')
) AS sub (id, subject, name, search_query)
JOIN topics subject ON subject.name = sub.subject AND subject.parent_id IS NULL;

-- Where a new AI topic goes when we can't tell its subject yet (SubjectGuesser.FALLBACK). Seeded,
-- so an admin can't remove it (and everything under it) by accident.
INSERT INTO topics (id, name, search_query) VALUES
    (121, 'Explore', 'learn something new explained');

-- The ids above were given by hand, so move the counter past them.
SELECT setval('topics_id_seq', (SELECT max(id) FROM topics));

-- Which topics each registered user picked. Guests' picks only live in their browser.
CREATE TABLE user_interests (
    user_id  BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    topic_id INT    NOT NULL REFERENCES topics (id) ON DELETE CASCADE,
    PRIMARY KEY (user_id, topic_id)
);


-- =================================================================================================
-- Videos and feedback
-- =================================================================================================

-- Videos found on YouTube. The feed is served only from this table, so browsing never spends
-- YouTube API quota. Titles come from YouTube and are untrusted: show them as plain text only.
CREATE TABLE videos (
    youtube_id    TEXT        PRIMARY KEY CHECK (youtube_id ~ '^[A-Za-z0-9_-]{11}$'),
    topic_id      INT         NOT NULL REFERENCES topics (id) ON DELETE CASCADE,
    title         TEXT        NOT NULL CHECK (char_length(title) <= 300),
    channel_title TEXT        NOT NULL CHECK (char_length(channel_title) <= 200),
    published_at  TIMESTAMPTZ NOT NULL,
    fetched_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX videos_topic_id_idx ON videos (topic_id);

-- One like or dislike per user and video. Private to the user who made it.
CREATE TABLE user_video_feedback (
    user_id    BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    youtube_id TEXT   NOT NULL REFERENCES videos (youtube_id) ON DELETE CASCADE,
    feedback   TEXT   NOT NULL CHECK (feedback IN ('liked', 'disliked')),
    PRIMARY KEY (user_id, youtube_id)
);


-- =================================================================================================
-- Admin
-- =================================================================================================

-- Videos that must never show up. Not a foreign key to videos on purpose: banning deletes the
-- video row (and everyone's likes of it), and this table is what stops FeedRefresher from saving it
-- again. It also lets an admin ban a video we haven't fetched yet. The title is copied at ban time
-- so the admin page can still show what was banned.
CREATE TABLE banned_videos (
    youtube_id TEXT        PRIMARY KEY CHECK (youtube_id ~ '^[A-Za-z0-9_-]{11}$'),
    title      TEXT        CHECK (char_length(title) <= 300),
    reason     TEXT        NOT NULL CHECK (char_length(reason) BETWEEN 1 AND 200),
    banned_by  BIGINT      REFERENCES users (id) ON DELETE SET NULL,
    banned_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Every ban, unban and topic removal, so admins are accountable for what they do (OWASP Logging
-- Cheat Sheet). Kept if the admin's account is deleted, with admin_id set to NULL.
CREATE TABLE admin_actions (
    id         BIGSERIAL   PRIMARY KEY,
    admin_id   BIGINT      REFERENCES users (id) ON DELETE SET NULL,
    action     TEXT        NOT NULL CHECK (action IN ('ban_user', 'unban_user', 'ban_video', 'unban_video', 'remove_topic')),
    target     TEXT        NOT NULL CHECK (char_length(target) BETWEEN 1 AND 100),
    reason     TEXT        CHECK (char_length(reason) <= 200),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- where the action came from; only shown to admins
    ip         INET
);

CREATE INDEX admin_actions_created_at_idx ON admin_actions (created_at DESC);


-- =================================================================================================
-- Watch history, playlists and the Study notebook
-- =================================================================================================

-- The videos each user pressed play on. One row per user and video: watching again just moves it
-- to the top. WatchHistoryRepository keeps only the newest 25 per user. Private to its user
-- (admins can't see it either).
CREATE TABLE watch_history (
    user_id    BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    youtube_id TEXT        NOT NULL REFERENCES videos (youtube_id) ON DELETE CASCADE,
    watched_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, youtube_id)
);

-- Listing and trimming a user's history both read their rows newest first.
CREATE INDEX watch_history_user_watched_idx ON watch_history (user_id, watched_at DESC);

-- Each user has a "Watch later" playlist (made the first time they open their playlists) plus any
-- they create. A video can be in several playlists.
CREATE TABLE playlists (
    id          BIGSERIAL   PRIMARY KEY,
    user_id     BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    name        TEXT        NOT NULL CHECK (char_length(name) BETWEEN 1 AND 50),
    -- the built-in "Watch later" playlist, which can't be renamed or deleted
    watch_later BOOLEAN     NOT NULL DEFAULT false,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- No two playlists of one user with the same name ("Math" and "math" count as the same), and at
-- most one Watch later each. PlaylistRepository looks for these names in duplicate-key errors.
CREATE UNIQUE INDEX playlists_user_name_key   ON playlists (user_id, lower(name));
CREATE UNIQUE INDEX playlists_one_watch_later ON playlists (user_id) WHERE watch_later;

CREATE TABLE playlist_videos (
    playlist_id BIGINT      NOT NULL REFERENCES playlists (id) ON DELETE CASCADE,
    youtube_id  TEXT        NOT NULL REFERENCES videos (youtube_id) ON DELETE CASCADE,
    added_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (playlist_id, youtube_id)
);

CREATE INDEX playlist_videos_youtube_id_idx ON playlist_videos (youtube_id);

-- The Study notebook's video list.
CREATE TABLE saved_videos (
    user_id    BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    youtube_id TEXT        NOT NULL REFERENCES videos (youtube_id) ON DELETE CASCADE,
    saved_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, youtube_id)
);

-- (The "idz" is a typo from the original migration, kept so existing names don't change.)
CREATE INDEX saved_videos_user_id_idz ON saved_videos (user_id);

-- A personal note on a notebook entry. Removing the entry removes the note.
CREATE TABLE study_notes (
    user_id    BIGINT      NOT NULL,
    youtube_id TEXT        NOT NULL,
    note       TEXT        NOT NULL DEFAULT '',
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, youtube_id),
    FOREIGN KEY (user_id, youtube_id) REFERENCES saved_videos (user_id, youtube_id) ON DELETE CASCADE,
    CONSTRAINT study_notes_length CHECK (char_length(note) <= 2000)
);


-- =================================================================================================
-- Summaries, quizzes and scoring
-- =================================================================================================

-- The summary and quiz the LLM wrote for a video (study/StudyGenerator). Written the first time
-- someone asks, then shared by everyone. LLM output is untrusted: the backend checks every field
-- before saving, and the frontend shows it as plain text only.
CREATE TABLE video_study (
    youtube_id TEXT        PRIMARY KEY REFERENCES videos (youtube_id) ON DELETE CASCADE,
    summary    TEXT        NOT NULL CHECK (char_length(summary) BETWEEN 1 AND 1000),
    -- [{ question, options: [4 strings], answerIndex, explanation }], 1 to 3 of them
    questions  JSONB       NOT NULL CHECK (jsonb_typeof(questions) = 'array'
                                           AND jsonb_array_length(questions) BETWEEN 1 AND 3),
    -- which Ollama model wrote it, so old ones can be found if we switch models
    model      TEXT        NOT NULL CHECK (char_length(model) BETWEEN 1 AND 100),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- for the daily generation limit, which counts rows from the last 24 hours
CREATE INDEX video_study_created_at_idx ON video_study (created_at);

-- Every signed-in user's quiz answers (see the README's "How scoring works"). The backend checks
-- each answer against video_study, so the browser never decides what's right.
--
-- Only the first answer to a question counts; the unique constraint makes that race-safe, since two
-- answers sent at once can't both insert. When an admin bans a video its quiz is deleted and
-- youtube_id here becomes NULL: the points stay (the user answered in good faith), and since NULLs
-- never clash in a unique constraint, a later new quiz for that video can be answered again.
CREATE TABLE quiz_attempts (
    id             BIGSERIAL   PRIMARY KEY,
    user_id        BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    youtube_id     TEXT        REFERENCES video_study (youtube_id) ON DELETE SET NULL
                               CHECK (youtube_id ~ '^[A-Za-z0-9_-]{11}$'),
    -- a quiz has at most 3 questions (StudyParser.MAX_QUESTIONS) of 4 options each
    question_index SMALLINT    NOT NULL CHECK (question_index BETWEEN 0 AND 2),
    choice         SMALLINT    NOT NULL CHECK (choice BETWEEN 0 AND 3),
    correct        BOOLEAN     NOT NULL,
    -- copied in at answer time, so changing the points rule later doesn't rewrite old scores
    points         INTEGER     NOT NULL CHECK (points BETWEEN 0 AND 100 AND (correct OR points = 0)),
    answered_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- QuizAttemptRepository uses this name in ON CONFLICT
    CONSTRAINT quiz_attempts_one_per_question UNIQUE (user_id, youtube_id, question_index)
);

-- for "this week" on the leaderboard, which sums points answered since Monday
CREATE INDEX quiz_attempts_answered_at_idx ON quiz_attempts (answered_at);

-- Days in a row (UTC) with at least one correct first answer. Stored so the leaderboard doesn't
-- have to scan everyone's history. A streak whose last_day is before yesterday has ended; the
-- leaderboard shows it as 0.
CREATE TABLE quiz_streaks (
    user_id      BIGINT  PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    current_days INTEGER NOT NULL CHECK (current_days >= 1),
    last_day     DATE    NOT NULL
);


-- =================================================================================================
-- AI topics
-- =================================================================================================

-- Users can add topics with AI (topics/TopicFinder). They're added to the shared catalog right
-- away, after the backend checks every field, and the LLM reviews them in the background. The
-- topics table's source, created_by and reviewed_at columns are for this.

-- "Algebra 2" and "algebra 2" are the same topic, so AI can't add a near-copy of one we have.
CREATE UNIQUE INDEX topics_name_lower_idx ON topics (lower(name));
-- for the per-user and per-day limits, which count recent AI topics
CREATE INDEX topics_ai_created_idx ON topics (created_at) WHERE source = 'ai';
-- the review queue, reloaded at startup
CREATE INDEX topics_unreviewed_idx ON topics (id) WHERE source = 'ai' AND reviewed_at IS NULL;

-- Names an admin removed, so the next person can't just ask the AI to add them again.
CREATE TABLE banned_topic_names (
    name_lower TEXT        PRIMARY KEY CHECK (char_length(name_lower) BETWEEN 1 AND 50),
    reason     TEXT        NOT NULL CHECK (char_length(reason) BETWEEN 1 AND 200),
    banned_by  BIGINT      REFERENCES users (id) ON DELETE SET NULL,
    banned_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);


-- =================================================================================================
-- Learning progress
-- =================================================================================================

-- Where a user is with each video in their Study notebook. Private, and removed with the entry.
CREATE TABLE learning_progress (
    user_id      BIGINT      NOT NULL,
    youtube_id   TEXT        NOT NULL,
    status       TEXT        NOT NULL DEFAULT 'planned',
    completed_at TIMESTAMPTZ,
    reviewed_at  TIMESTAMPTZ,
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, youtube_id),
    FOREIGN KEY (user_id, youtube_id) REFERENCES saved_videos (user_id, youtube_id) ON DELETE CASCADE,
    CONSTRAINT learning_progress_status     CHECK (status IN ('planned', 'in_progress', 'completed')),
    -- completed_at is set exactly when the video is completed
    CONSTRAINT learning_progress_completion CHECK ((status = 'completed') = (completed_at IS NOT NULL)),
    -- a review can only come after completing it
    CONSTRAINT learning_progress_review     CHECK (
        reviewed_at IS NULL OR (status = 'completed' AND reviewed_at >= completed_at))
);
