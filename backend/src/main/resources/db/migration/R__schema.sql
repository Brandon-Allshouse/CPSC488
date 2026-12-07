-- BrainFeed database schema. This is the only schema file: edit it in place for every change.
--
-- Flyway runs it as a "repeatable" migration (the R__ prefix): on backend startup it runs again
-- whenever its contents have changed (see Database.migrate). So it runs on brand new databases AND
-- on ones that already have tables and data, and every statement must be safe to run twice:
--
--   new table        CREATE TABLE IF NOT EXISTS ...
--   new column       ALTER TABLE t ADD COLUMN IF NOT EXISTS ...
--   new index        CREATE [UNIQUE] INDEX IF NOT EXISTS ...
--   new constraint   on a new table, inline in CREATE TABLE. On an existing table there's no
--                    IF NOT EXISTS, so wrap it in a DO block that checks pg_constraint first.
--   new seed row     INSERT ... ON CONFLICT DO NOTHING
--   removing things  DROP ... IF EXISTS, in "Cleanup" at the end
--
-- A CREATE TABLE IF NOT EXISTS does nothing to a table that already exists, so adding a column
-- or constraint to an existing table needs its own ALTER below the CREATE, not an edit inside it.
-- SchemaTest runs this file twice and on an older database to catch mistakes.
--
-- Defense in depth: many CHECKs below repeat the backend's own validation, so the database still
-- refuses bad data if a future code path forgets to validate.

-- Every rerun skips what already exists, and Postgres says so with a NOTICE per table and index,
-- which Flyway logs as WARN (about 50 lines). Only real warnings are worth showing. LOCAL means
-- it ends with this run instead of sticking to a pooled connection.
SET LOCAL client_min_messages = warning;


-- =================================================================================================
-- Users and sessions
-- =================================================================================================

-- There's deliberately no endpoint that makes someone an admin, so a bug or a stolen session can't
-- be used to grant it. Admins are made by hand in the database (see "Admin accounts" in the README).
-- A banned user can't log in, and banning ends all of their sessions (AdminRepository.banUser).
CREATE TABLE IF NOT EXISTS users (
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
    -- IpRetention clears each one 90 days after it was written (created_at, last_login_at).
    signup_ip     INET,
    last_login_ip INET,
    last_login_at TIMESTAMPTZ,

    -- These patterns must match AuthController.java and frontend/src/validation.ts. If you change a
    -- rule, change all three. Editing it here only affects new databases: also add a DROP CONSTRAINT
    -- IF EXISTS plus ADD CONSTRAINT under "Changes to existing tables" at the end (see the header).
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
CREATE UNIQUE INDEX IF NOT EXISTS users_email_key    ON users (email);
CREATE UNIQUE INDEX IF NOT EXISTS users_username_key ON users (lower(username));

-- Server-side login sessions (see SessionRepository). Only a SHA-256 hash of the cookie token is
-- stored, so a leaked database can't be used to hijack sessions. A session is valid while
-- expires_at is in the future AND last_seen_at is within the idle timeout.
CREATE TABLE IF NOT EXISTS sessions (
    -- only SHA-256 hex digests, never a raw session token
    token_hash   TEXT        PRIMARY KEY CONSTRAINT sessions_token_is_sha256 CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    user_id      BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at   TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS sessions_user_id_idx    ON sessions (user_id);
CREATE INDEX IF NOT EXISTS sessions_expires_at_idx ON sessions (expires_at);


-- =================================================================================================
-- Topics and interests
-- =================================================================================================

-- A topic with no parent_id is a subject (Math); one with a parent is a sub-subject (Algebra 2).
-- Picking a subject gets you videos from it and everything under it. At most three levels: a typed
-- topic can sit under a seeded sub-subject (Cybersecurity > Security Certifications > CISSP), and
-- the feed looks exactly that far down (VideoRepository.page), so nothing goes deeper.
--
-- search_query is what FeedRefresher searches YouTube for; it's never sent to the browser.
CREATE TABLE IF NOT EXISTS topics (
    id                SERIAL      PRIMARY KEY,
    -- unique across all topics, since names are shown on their own in the picker
    name              TEXT        NOT NULL UNIQUE CHECK (char_length(name) BETWEEN 1 AND 50),
    search_query      TEXT        NOT NULL CHECK (char_length(search_query) BETWEEN 1 AND 100),
    -- When videos were last fetched; NULL means never. Each search costs 100 of the 10,000 daily
    -- YouTube API units, so each topic is re-searched about once a week (FeedRefresher).
    videos_fetched_at TIMESTAMPTZ,
    parent_id         INT         REFERENCES topics (id) ON DELETE CASCADE,
    -- 'seeded' comes from this file, 'ai' was suggested by the LLM and added by a user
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

CREATE INDEX IF NOT EXISTS topics_parent_id_idx ON topics (parent_id);
-- "Algebra 2" and "algebra 2" are the same topic, so AI can't add a near-copy of one we have.
-- Made before the seeds, since the newer seed INSERTs below name it in ON CONFLICT.
CREATE UNIQUE INDEX IF NOT EXISTS topics_name_lower_idx ON topics (lower(name));

-- The first seeded catalog, ids 1 to 121. These lists are closed: new seeds go in the block after
-- Explore, with high ids (it explains why). ON CONFLICT keeps reruns from duplicating.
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
    (20, 'Business',      'business basics explained')
ON CONFLICT DO NOTHING;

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
    -- these two move to their own subjects below; this list stays as it shipped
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
JOIN topics subject ON subject.name = sub.subject AND subject.parent_id IS NULL
ON CONFLICT DO NOTHING;

-- Where a new AI topic goes when we can't tell its subject yet (SubjectGuesser.FALLBACK). Seeded,
-- so an admin can't remove it (and everything under it) by accident.
INSERT INTO topics (id, name, search_query) VALUES
    (121, 'Explore', 'learn something new explained')
ON CONFLICT DO NOTHING;

-- Subjects added 2026-11-28. Typed topics showed what was missing: CISSP and Security+ ended up in
-- Business and Programming because there was nowhere better to put them.
--   Cybersecurity           its own field (certs, hacking, risk and compliance), not a kind of
--                           programming. The old Programming sub-subject (id 37) becomes the
--                           subject, so its videos and followers stay.
--   Information Technology  networking, cloud, Linux and IT support (CCNA, AWS, Azure, A+) are
--                           running systems, not writing code or engineering.
--   AI and Data Science     one of the most asked-about fields; Machine Learning (id 38) moves
--                           here from Programming.
--
-- Ids start at 1,000,001 instead of "the next free id": typed topics take ids from the same
-- counter, so 122, 123... can already be AI topics on a real database (on one dev database
-- Explore itself became 123 that way). The counter is capped below 1,000,000 further down, so the
-- two ranges can never meet. Put later seeds after the highest id here.
--
-- If someone already typed one of these names, that AI topic becomes the seed in place (ON
-- CONFLICT ... DO UPDATE): same id, so its followers, videos and quizzes stay, and it moves to
-- where the seed belongs. A seeded row with the name is left alone, so reruns change nothing.
UPDATE topics SET parent_id = NULL WHERE id = 37 AND source = 'seeded' AND parent_id IS NOT NULL;

INSERT INTO topics (id, name, search_query) VALUES
    (1000001, 'Information Technology', 'information technology explained'),
    (1000002, 'AI and Data Science',    'ai and data science explained')
ON CONFLICT ((lower(name))) DO UPDATE
    SET name = EXCLUDED.name, parent_id = NULL, source = 'seeded', search_query = EXCLUDED.search_query
    WHERE topics.source = 'ai';

UPDATE topics t SET parent_id = s.id
FROM topics s
WHERE t.id = 38 AND t.source = 'seeded' AND s.name = 'AI and Data Science' AND s.parent_id IS NULL
  AND t.parent_id IS DISTINCT FROM s.id;

-- In learning order, like the first list.
INSERT INTO topics (id, parent_id, name, search_query)
SELECT sub.id, subject.id, sub.name, sub.search_query
FROM (VALUES
    (1000003, 'Cybersecurity',          'Network Security',               'network security explained'),
    (1000004, 'Cybersecurity',          'Cryptography',                   'cryptography explained'),
    (1000005, 'Cybersecurity',          'Ethical Hacking',                'ethical hacking explained'),
    (1000006, 'Cybersecurity',          'Incident Response',              'cybersecurity incident response explained'),
    (1000007, 'Cybersecurity',          'Cloud Security',                 'cloud security explained'),
    (1000008, 'Cybersecurity',          'Governance Risk and Compliance', 'governance risk and compliance explained'),
    (1000009, 'Cybersecurity',          'Security Certifications',        'cybersecurity certification exam prep'),

    (1000010, 'Information Technology', 'Computer Networking',            'computer networking explained'),
    (1000011, 'Information Technology', 'Linux',                          'linux basics explained'),
    (1000012, 'Information Technology', 'IT Support',                     'it support basics explained'),
    (1000013, 'Information Technology', 'Cloud Computing',                'cloud computing explained'),
    (1000014, 'Information Technology', 'DevOps',                         'devops explained'),

    (1000015, 'AI and Data Science',    'Data Analysis',                  'data analysis explained'),
    (1000016, 'AI and Data Science',    'Deep Learning',                  'deep learning explained'),
    (1000017, 'AI and Data Science',    'Generative AI',                  'generative ai explained')
) AS sub (id, subject, name, search_query)
JOIN topics subject ON subject.name = sub.subject AND subject.parent_id IS NULL
ON CONFLICT ((lower(name))) DO UPDATE
    SET name = EXCLUDED.name, parent_id = EXCLUDED.parent_id, source = 'seeded', search_query = EXCLUDED.search_query
    WHERE topics.source = 'ai';

-- Never more than three levels, since the feed looks no further. Taking over a typed subject as a
-- sub-subject above moves its topics one level down, which is fine; this lifts anything that would
-- end up a fourth level to its grandparent instead.
UPDATE topics t SET parent_id = p.parent_id
FROM topics p, topics g
WHERE t.parent_id = p.id AND p.parent_id = g.id AND g.parent_id IS NOT NULL;

-- Typed topics get ids from this counter, so keep it below the seeds from 1,000,001 up. Past the
-- cap a new topic fails to save instead of taking a seed's id. The ids above were given by hand,
-- so move the counter past the first list; GREATEST keeps a rerun from moving it backwards.
ALTER SEQUENCE topics_id_seq MAXVALUE 999999;
SELECT setval('topics_id_seq', GREATEST((SELECT max(id) FROM topics WHERE id < 1000000),
                                        (SELECT last_value FROM topics_id_seq)));

-- Which topics each registered user picked. Guests' picks only live in their browser.
CREATE TABLE IF NOT EXISTS user_interests (
    user_id  BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    topic_id INT    NOT NULL REFERENCES topics (id) ON DELETE CASCADE,
    PRIMARY KEY (user_id, topic_id)
);

-- The primary key starts with user_id, so "who follows this topic" (the admin AI topic list,
-- FeedRefresher picking topics, removing a topic) would scan every user's interests without this.
CREATE INDEX IF NOT EXISTS user_interests_topic_id_idx ON user_interests (topic_id);


-- =================================================================================================
-- Videos and feedback
-- =================================================================================================

-- Videos found on YouTube. The feed is served only from this table, so browsing never spends
-- YouTube API quota. Titles come from YouTube and are untrusted: show them as plain text only.
CREATE TABLE IF NOT EXISTS videos (
    youtube_id    TEXT        PRIMARY KEY CHECK (youtube_id ~ '^[A-Za-z0-9_-]{11}$'),
    topic_id      INT         NOT NULL REFERENCES topics (id) ON DELETE CASCADE,
    title         TEXT        NOT NULL CHECK (char_length(title) <= 300),
    channel_title TEXT        NOT NULL CHECK (char_length(channel_title) <= 200),
    published_at  TIMESTAMPTZ NOT NULL,
    fetched_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS videos_topic_id_idx ON videos (topic_id);

-- One row per YouTube search FeedRefresher starts (failed ones too, since YouTube charges for
-- them), so the 80-a-day search budget is counted here and survives restarts. It used to be
-- counted from topics.videos_fetched_at plus a counter in memory: a restart dropped the counter,
-- and deleting a searched topic gave its search back. No link to topics on purpose, for the same
-- reason. Rows older than two days are deleted as new ones are added (TopicRepository.recordSearch).
CREATE TABLE IF NOT EXISTS youtube_searches (
    id          BIGSERIAL   PRIMARY KEY,
    searched_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS youtube_searches_searched_at_idx ON youtube_searches (searched_at);

-- Carries the last day's searches over when this table is first added. Only an empty table gets
-- them, and since every search is logged here first, that only happens on the upgrade.
INSERT INTO youtube_searches (searched_at)
SELECT videos_fetched_at FROM topics
WHERE videos_fetched_at > now() - interval '1 day'
  AND NOT EXISTS (SELECT 1 FROM youtube_searches);

-- One like or dislike per user and video. Private to the user who made it.
CREATE TABLE IF NOT EXISTS user_video_feedback (
    user_id    BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    youtube_id TEXT   NOT NULL REFERENCES videos (youtube_id) ON DELETE CASCADE,
    feedback   TEXT   NOT NULL CHECK (feedback IN ('liked', 'disliked')),
    PRIMARY KEY (user_id, youtube_id)
);

-- Every foreign key column needs an index (unless an index already starts with it), or deleting
-- the parent row scans the whole table while holding locks. Banning a video or removing a topic
-- deletes videos, and before these indexes removing a topic with 10 videos took 180 ms.
CREATE INDEX IF NOT EXISTS user_video_feedback_youtube_id_idx ON user_video_feedback (youtube_id);


-- =================================================================================================
-- Admin
-- =================================================================================================

-- Videos that must never show up. Not a foreign key to videos on purpose: banning deletes the
-- video row (and everyone's likes of it), and this table is what stops FeedRefresher from saving it
-- again. It also lets an admin ban a video we haven't fetched yet. The title is copied at ban time
-- so the admin page can still show what was banned.
CREATE TABLE IF NOT EXISTS banned_videos (
    youtube_id TEXT        PRIMARY KEY CHECK (youtube_id ~ '^[A-Za-z0-9_-]{11}$'),
    title      TEXT        CHECK (char_length(title) <= 300),
    reason     TEXT        NOT NULL CHECK (char_length(reason) BETWEEN 1 AND 200),
    banned_by  BIGINT      REFERENCES users (id) ON DELETE SET NULL,
    banned_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Deleting an admin's account sets these to NULL (see user_video_feedback_youtube_id_idx for why
-- every foreign key gets an index). Most rows have one, but the partial index skips the rest.
CREATE INDEX IF NOT EXISTS banned_videos_banned_by_idx ON banned_videos (banned_by) WHERE banned_by IS NOT NULL;

-- Every ban, unban, topic removal, quiz rewrite or dismissal and Quick read change, so admins are
-- accountable for what they do (OWASP Logging Cheat Sheet). Kept if the admin's account is
-- deleted, with admin_id set to NULL. The list of actions is kept up to date under "Changes to
-- existing tables" (admin_actions_action_check), since editing it here only affects new databases.
CREATE TABLE IF NOT EXISTS admin_actions (
    id         BIGSERIAL   PRIMARY KEY,
    admin_id   BIGINT      REFERENCES users (id) ON DELETE SET NULL,
    action     TEXT        NOT NULL CHECK (action IN ('ban_user', 'unban_user', 'ban_video', 'unban_video', 'remove_topic')),
    target     TEXT        NOT NULL CHECK (char_length(target) BETWEEN 1 AND 100),
    reason     TEXT        CHECK (char_length(reason) <= 200),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- where the action came from; only shown to admins, and cleared after 90 days (IpRetention)
    ip         INET
);

CREATE INDEX IF NOT EXISTS admin_actions_created_at_idx ON admin_actions (created_at DESC);
-- for deleting an admin's account; removals by the AI review have no admin, so they're left out
CREATE INDEX IF NOT EXISTS admin_actions_admin_id_idx ON admin_actions (admin_id) WHERE admin_id IS NOT NULL;


-- =================================================================================================
-- Watch history, playlists and the Study notebook
-- =================================================================================================

-- The videos each user pressed play on. One row per user and video: watching again just moves it
-- to the top. WatchHistoryRepository keeps only the newest 25 per user. Private to its user
-- (admins can't see it either).
CREATE TABLE IF NOT EXISTS watch_history (
    user_id    BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    youtube_id TEXT        NOT NULL REFERENCES videos (youtube_id) ON DELETE CASCADE,
    watched_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, youtube_id)
);

-- Listing and trimming a user's history both read their rows newest first.
CREATE INDEX IF NOT EXISTS watch_history_user_watched_idx ON watch_history (user_id, watched_at DESC);
-- for deleting a video (see user_video_feedback_youtube_id_idx)
CREATE INDEX IF NOT EXISTS watch_history_youtube_id_idx ON watch_history (youtube_id);

-- Each user has a "Watch later" playlist (made the first time they open their playlists) plus any
-- they create. A video can be in several playlists.
CREATE TABLE IF NOT EXISTS playlists (
    id          BIGSERIAL   PRIMARY KEY,
    user_id     BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    name        TEXT        NOT NULL CHECK (char_length(name) BETWEEN 1 AND 50),
    -- the built-in "Watch later" playlist, which can't be renamed or deleted
    watch_later BOOLEAN     NOT NULL DEFAULT false,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- No two playlists of one user with the same name ("Math" and "math" count as the same), and at
-- most one Watch later each. PlaylistRepository looks for these names in duplicate-key errors.
CREATE UNIQUE INDEX IF NOT EXISTS playlists_user_name_key   ON playlists (user_id, lower(name));
CREATE UNIQUE INDEX IF NOT EXISTS playlists_one_watch_later ON playlists (user_id) WHERE watch_later;

CREATE TABLE IF NOT EXISTS playlist_videos (
    playlist_id BIGINT      NOT NULL REFERENCES playlists (id) ON DELETE CASCADE,
    youtube_id  TEXT        NOT NULL REFERENCES videos (youtube_id) ON DELETE CASCADE,
    added_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (playlist_id, youtube_id)
);

CREATE INDEX IF NOT EXISTS playlist_videos_youtube_id_idx ON playlist_videos (youtube_id);

-- The Study notebook's video list.
CREATE TABLE IF NOT EXISTS saved_videos (
    user_id    BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    youtube_id TEXT        NOT NULL REFERENCES videos (youtube_id) ON DELETE CASCADE,
    saved_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, youtube_id)
);

-- No separate user_id index: the primary key already finds a user's saved videos. This one is for
-- deletes of a video, which would otherwise scan every user's notebook.
CREATE INDEX IF NOT EXISTS saved_videos_youtube_id_idx ON saved_videos (youtube_id);

-- A personal note on a notebook entry. Removing the entry removes the note.
CREATE TABLE IF NOT EXISTS study_notes (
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
CREATE TABLE IF NOT EXISTS video_study (
    youtube_id TEXT        PRIMARY KEY REFERENCES videos (youtube_id) ON DELETE CASCADE,
    summary    TEXT        NOT NULL CHECK (char_length(summary) BETWEEN 1 AND 1000),
    -- [{ question, options: [4 strings], answerIndex, explanation }]; up to 5 of them since the
    -- CHECK was replaced under "Changes to existing tables" (video_study_questions_check)
    questions  JSONB       NOT NULL CHECK (jsonb_typeof(questions) = 'array'
                                           AND jsonb_array_length(questions) BETWEEN 1 AND 3),
    -- which Ollama model wrote it, so old ones can be found if we switch models
    model      TEXT        NOT NULL CHECK (char_length(model) BETWEEN 1 AND 100),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- for the daily generation limit, which counts rows from the last 24 hours
CREATE INDEX IF NOT EXISTS video_study_created_at_idx ON video_study (created_at);

-- Every signed-in user's quiz answers (see the README's "How scoring works"). The backend checks
-- each answer against video_study, so the browser never decides what's right.
--
-- Only the first answer to a question counts; the unique constraint makes that race-safe, since two
-- answers sent at once can't both insert. When an admin bans a video its quiz is deleted and
-- youtube_id here becomes NULL: the points stay (the user answered in good faith), and since NULLs
-- never clash in a unique constraint, a later new quiz for that video can be answered again.
CREATE TABLE IF NOT EXISTS quiz_attempts (
    id             BIGSERIAL   PRIMARY KEY,
    user_id        BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    youtube_id     TEXT        REFERENCES video_study (youtube_id) ON DELETE SET NULL
                               CHECK (youtube_id ~ '^[A-Za-z0-9_-]{11}$'),
    -- a quiz has at most 5 questions (StudyMaterial.MAX_QUESTIONS) of 4 options each; this CHECK is
    -- replaced with 0-4 under "Changes to existing tables" (quiz_attempts_question_index_check)
    question_index SMALLINT    NOT NULL CHECK (question_index BETWEEN 0 AND 2),
    choice         SMALLINT    NOT NULL CHECK (choice BETWEEN 0 AND 3),
    correct        BOOLEAN     NOT NULL,
    -- copied in at answer time, so changing the points rule later doesn't rewrite old scores
    points         INTEGER     NOT NULL CHECK (points BETWEEN 0 AND 100 AND (correct OR points = 0)),
    answered_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- QuizAttemptRepository uses this name in ON CONFLICT
    CONSTRAINT quiz_attempts_one_per_question UNIQUE (user_id, youtube_id, question_index)
);

-- The leaderboard sums points by user since a date ("this week" starts Monday). Carrying user_id,
-- points and correct in the index lets the weekly board read only the index, not every row.
CREATE INDEX IF NOT EXISTS quiz_attempts_scores_idx ON quiz_attempts (answered_at) INCLUDE (user_id, points, correct);
-- Banning a video deletes its quiz, which sets youtube_id to NULL here; without this that update
-- scans every answer.
CREATE INDEX IF NOT EXISTS quiz_attempts_youtube_id_idx ON quiz_attempts (youtube_id);
-- "Review what you missed" lists one user's wrong answers newest first. Without this it walked
-- past everyone else's answers to find 200 of theirs.
CREATE INDEX IF NOT EXISTS quiz_attempts_missed_idx ON quiz_attempts (user_id, answered_at DESC, id DESC) WHERE NOT correct;

-- Days in a row (UTC) with at least one correct first answer. Stored so the leaderboard doesn't
-- have to scan everyone's history. A streak whose last_day is before yesterday has ended (the
-- leaderboard shows it as 0) unless the freezes held cover the days missed since: freezes_held,
-- added under "Changes to existing tables", and progress/StreakFreezes.
CREATE TABLE IF NOT EXISTS quiz_streaks (
    user_id      BIGINT  PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    current_days INTEGER NOT NULL CHECK (current_days >= 1),
    last_day     DATE    NOT NULL
);


-- =================================================================================================
-- AI topics
-- =================================================================================================

-- Users can add topics with AI (topics/TopicFinder). They're added right away, after the backend
-- checks every field, and the LLM reviews them in the background. Until the review passes them only
-- their followers see them (the listed column, further down). The topics table's source,
-- created_by and reviewed_at columns are for this.

-- topics_name_lower_idx (no near-copies by case) is made next to the topics table, before the seeds.
-- for the per-user and per-day limits, which count recent AI topics
CREATE INDEX IF NOT EXISTS topics_ai_created_idx ON topics (created_at) WHERE source = 'ai';
-- the review queue, reloaded at startup
CREATE INDEX IF NOT EXISTS topics_unreviewed_idx ON topics (id) WHERE source = 'ai' AND reviewed_at IS NULL;
-- The 10-a-day limit counts one user's recent topics, and deleting a user sets created_by to NULL;
-- both would read the whole table without this. Only typed topics have a creator, so it stays small.
CREATE INDEX IF NOT EXISTS topics_created_by_idx ON topics (created_by, created_at) WHERE created_by IS NOT NULL;

-- Names an admin removed, so the next person can't just ask the AI to add them again.
CREATE TABLE IF NOT EXISTS banned_topic_names (
    name_lower TEXT        PRIMARY KEY CHECK (char_length(name_lower) BETWEEN 1 AND 50),
    reason     TEXT        NOT NULL CHECK (char_length(reason) BETWEEN 1 AND 200),
    banned_by  BIGINT      REFERENCES users (id) ON DELETE SET NULL,
    banned_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- for deleting an admin's account (names the AI review blocked have no admin)
CREATE INDEX IF NOT EXISTS banned_topic_names_banned_by_idx ON banned_topic_names (banned_by) WHERE banned_by IS NOT NULL;


-- =================================================================================================
-- Learning progress
-- =================================================================================================

-- Where a user is with each video in their Study notebook. Private, and removed with the entry.
CREATE TABLE IF NOT EXISTS learning_progress (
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


-- =================================================================================================
-- Reviewing missed questions
-- =================================================================================================

-- "Review what you missed" (review/MissedQuestionRepository). The missed list isn't stored: it's
-- read from quiz_attempts (wrong first answers). This only remembers which ones a user has since
-- retried correctly, so a retry never touches quiz_attempts, the points or the leaderboard.
--
-- The primary key makes clearing race-safe: parallel right retries can't insert twice (the
-- repository uses ON CONFLICT DO NOTHING). It references video_study, not videos, so when a quiz
-- is deleted (banned video, or rewritten) its clears go with it, just like the answers detach.
CREATE TABLE IF NOT EXISTS missed_question_clears (
    user_id        BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    youtube_id     TEXT        NOT NULL REFERENCES video_study (youtube_id) ON DELETE CASCADE,
    -- same range as quiz_attempts.question_index, also replaced with 0-4 under "Changes to existing
    -- tables" (missed_question_clears_question_index_check)
    question_index SMALLINT    NOT NULL CHECK (question_index BETWEEN 0 AND 2),
    cleared_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, youtube_id, question_index)
);

-- for the cascade: removing a topic deletes every quiz under it
CREATE INDEX IF NOT EXISTS missed_question_clears_youtube_id_idx ON missed_question_clears (youtube_id);

-- When a missed question comes back in the feed's Review cards (review/ReviewSchedule). No row
-- means it hasn't been retried wrong yet: it's due once the first miss is 10 minutes old. Each
-- wrong retry (feed or Review tab) adds one to misses and pushes due_at 1, 3, then 7 days out.
-- A right retry clears the question and deletes this row. Like the clears it references
-- video_study, so a banned or rewritten quiz takes its schedule with it.
CREATE TABLE IF NOT EXISTS missed_question_schedule (
    user_id        BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    youtube_id     TEXT        NOT NULL REFERENCES video_study (youtube_id) ON DELETE CASCADE,
    -- same 0-4 as quiz_attempts.question_index
    question_index SMALLINT    NOT NULL CHECK (question_index BETWEEN 0 AND 4),
    -- ReviewSchedule.MAX_MISSES: the count stops there, so retrying wrong forever can't overflow it
    misses         SMALLINT    NOT NULL CHECK (misses BETWEEN 1 AND 1000),
    due_at         TIMESTAMPTZ NOT NULL,
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, youtube_id, question_index),
    -- ReviewSchedule's gaps are 1 to 7 days, always counted from the wrong retry
    CONSTRAINT missed_question_schedule_gap CHECK (
        due_at BETWEEN updated_at + interval '1 day' AND updated_at + interval '7 days')
);

-- for the cascade when a quiz is deleted
CREATE INDEX IF NOT EXISTS missed_question_schedule_youtube_id_idx ON missed_question_schedule (youtube_id);


-- =================================================================================================
-- Quiz reports
-- =================================================================================================

-- Signed-in users flag a video's AI summary or quiz as wrong (study/QuizReportController), and
-- admins see the most reported ones on the admin page. One row per user and video: reporting again
-- just updates it, so one person can't make a quiz look worse than it is. It references
-- video_study, not videos, so when an admin has a quiz rewritten (or bans the video) its reports go
-- with it: they were about the old text. Deleting the account deletes the user's reports.
CREATE TABLE IF NOT EXISTS quiz_reports (
    user_id     BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    youtube_id  TEXT        NOT NULL REFERENCES video_study (youtube_id) ON DELETE CASCADE,
    -- QuizReportController.REASONS
    reason      TEXT        NOT NULL CHECK (reason IN ('wrong_answer', 'confusing', 'not_about_video', 'other')),
    -- optional words from the user, cleaned to one line (QuizReportController.MAX_DETAILS)
    details     TEXT        CHECK (char_length(details) BETWEEN 1 AND 200 AND details !~ '[[:cntrl:]]'),
    reported_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, youtube_id)
);

-- counting a video's reports for the admin list, and the cascade when its quiz is deleted
CREATE INDEX IF NOT EXISTS quiz_reports_youtube_id_idx ON quiz_reports (youtube_id);


-- =================================================================================================
-- Quick reads from Wikipedia
-- =================================================================================================

-- The opening of each topic's Wikipedia article, shown as a "Quick read" card in the feed
-- (reading/ReadingRefresher fetches them slowly in the background through Wikipedia's API). One
-- row per topic that has been looked up. page_id NULL means no article clearly fits, so the topic
-- isn't looked up again until the row is old enough to retry. The text is CC BY-SA, so the card
-- always credits Wikipedia and links the article (built from page_id; no URL is stored).
-- Readings now also come from Wikibooks, Wikiversity and arXiv, one row per topic and source,
-- each with its own id: see topic_readings in "Changes to existing tables".
CREATE TABLE IF NOT EXISTS topic_readings (
    topic_id   INT         PRIMARY KEY REFERENCES topics (id) ON DELETE CASCADE,
    page_id    BIGINT      CHECK (page_id > 0),
    -- ReadingText.MAX_TITLE and MAX_EXTRACT
    title      TEXT        CHECK (char_length(title) BETWEEN 1 AND 255),
    extract    TEXT        CHECK (char_length(extract) BETWEEN 1 AND 700),
    fetched_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    -- found (all three set) or not found (none set), never half of each
    CONSTRAINT topic_readings_found_or_not CHECK (
        (page_id IS NULL AND title IS NULL AND extract IS NULL)
        OR (page_id IS NOT NULL AND title IS NOT NULL AND extract IS NOT NULL)),
    -- Wikipedia text is untrusted. Paragraph breaks are the only control characters ReadingText keeps.
    CONSTRAINT topic_readings_title_no_control   CHECK (title !~ '[[:cntrl:]]'),
    CONSTRAINT topic_readings_extract_no_control CHECK (extract !~ '[\x01-\x09\x0b-\x1f\x7f]')
);

-- No index on fetched_at: the refresher's pick sorts on more than that and joins every topic
-- anyway, and the table only has one row per topic.

-- Wikimedia Commons files an admin hid from Quick reads (SECURITY.md gap 26). A new upload to the
-- same file name changes what the card shows, so hiding a picture takes it off every reading that
-- has it and blocks the file name: ReadingRepository.save leaves the picture off when a refresh
-- finds it again, and every read of a picture checks this table too. Keyed by the name exactly as
-- topic_readings.image_file stores it (same CHECK). id is for the admin page's "Allow picture
-- again", so a file name never has to go in a URL. hidden_from says which reading it was hidden
-- on ("Photosynthesis - Wikipedia"), for the admin list; the full story is in admin_actions.
CREATE TABLE IF NOT EXISTS blocked_commons_files (
    file_name   TEXT        PRIMARY KEY
        CHECK (char_length(file_name) BETWEEN 1 AND 240 AND file_name !~ '[[:cntrl:]#<>|{}/:_]|\[|\]'),
    id          BIGINT      GENERATED ALWAYS AS IDENTITY UNIQUE,
    hidden_from TEXT        CHECK (char_length(hidden_from) BETWEEN 1 AND 120 AND hidden_from !~ '[[:cntrl:]]'),
    reason      TEXT        NOT NULL CHECK (char_length(reason) BETWEEN 1 AND 200),
    blocked_by  BIGINT      REFERENCES users (id) ON DELETE SET NULL,
    blocked_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- for deleting an admin's account, like banned_videos_banned_by_idx
CREATE INDEX IF NOT EXISTS blocked_commons_files_blocked_by_idx ON blocked_commons_files (blocked_by) WHERE blocked_by IS NOT NULL;


-- =================================================================================================
-- Two-step verification (authenticator app codes and recovery codes)
-- =================================================================================================

-- One row per user who has started or finished setting up an authenticator app (auth/Mfa). The
-- secret is AES-256-GCM encrypted with MFA_ENCRYPTION_KEY, which is never stored here, so a copy
-- of the database alone can't make codes. enabled_at NULL means setup is waiting for the first
-- code, and login doesn't ask for one yet.
CREATE TABLE IF NOT EXISTS user_mfa (
    user_id          BIGINT      PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    -- version byte + 12-byte nonce + 20-byte secret + 16-byte tag (SecretCipher)
    secret_encrypted BYTEA       NOT NULL CONSTRAINT user_mfa_secret_size CHECK (octet_length(secret_encrypted) = 49),
    enabled_at       TIMESTAMPTZ,
    -- The newest 30-second step a code was accepted for. A code is only accepted for a later
    -- step, which is what stops the same code working twice (Mfa.checkCode updates it atomically).
    last_used_step   BIGINT      CONSTRAINT user_mfa_step_positive CHECK (last_used_step >= 0),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Ten one-time codes per user, made when two-step verification is turned on. Only an
-- HMAC-SHA-256 of each is kept (auth/RecoveryCodes explains why that's enough here). used_at is
-- set instead of deleting the row, so the count left can be shown.
CREATE TABLE IF NOT EXISTS mfa_recovery_codes (
    user_id    BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    code_hash  TEXT        NOT NULL CONSTRAINT mfa_recovery_codes_hash_is_hmac CHECK (code_hash ~ '^[0-9a-f]{64}$'),
    used_at    TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, code_hash)
);

-- A login whose password was right but whose code hasn't been entered yet. The browser holds the
-- token in an HttpOnly cookie for 5 minutes; like sessions, only its SHA-256 is stored. It's
-- deleted when the code is right or after 5 wrong codes; expired ones are deleted whenever a right
-- password starts a new code step.
CREATE TABLE IF NOT EXISTS mfa_pending_logins (
    token_hash      TEXT        PRIMARY KEY CONSTRAINT mfa_pending_logins_token_is_sha256 CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    user_id         BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    failed_attempts SMALLINT    NOT NULL DEFAULT 0 CONSTRAINT mfa_pending_logins_attempts_range CHECK (failed_attempts BETWEEN 0 AND 5),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at      TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS mfa_pending_logins_user_id_idx    ON mfa_pending_logins (user_id);
CREATE INDEX IF NOT EXISTS mfa_pending_logins_expires_at_idx ON mfa_pending_logins (expires_at);


-- =================================================================================================
-- Changes to existing tables
-- =================================================================================================

-- Columns and constraints added to a table after it first shipped go here, as ALTERs that are
-- safe to run again (see the header).

-- Video length in seconds (YouTubeClient looks it up after each search), so cards can show it now
-- that the feed has long videos too. NULL until a video's topic is next refreshed. Up to a day;
-- YouTube caps uploads at 12 hours.
ALTER TABLE videos ADD COLUMN IF NOT EXISTS duration_seconds INTEGER
    CONSTRAINT videos_duration_range CHECK (duration_seconds BETWEEN 0 AND 86400);

-- What the model read to write a summary and quiz (StudyGenerator): the video's captions or its
-- description. NULL on quizzes written before transcripts, which all came from the description.
-- The transcript itself isn't kept: it's only needed once, and it can be long.
ALTER TABLE video_study ADD COLUMN IF NOT EXISTS source TEXT
    CONSTRAINT video_study_source_valid CHECK (source IN ('transcript', 'description'));

-- Quizzes went from 2 questions to 5 (StudyMaterial.MAX_QUESTIONS). Answers point at a question by
-- its place in the quiz (question_index), so older quizzes are topped up by adding questions after
-- their own, never by replacing them (StudyParser.toppedUp): an answer already given still means
-- the same question. These replace the CHECKs written inline above, which only allowed 3.
ALTER TABLE video_study DROP CONSTRAINT IF EXISTS video_study_questions_check;
ALTER TABLE video_study ADD CONSTRAINT video_study_questions_check CHECK (
    jsonb_typeof(questions) = 'array' AND jsonb_array_length(questions) BETWEEN 1 AND 5);
ALTER TABLE quiz_attempts DROP CONSTRAINT IF EXISTS quiz_attempts_question_index_check;
ALTER TABLE quiz_attempts ADD CONSTRAINT quiz_attempts_question_index_check CHECK (question_index BETWEEN 0 AND 4);
ALTER TABLE missed_question_clears DROP CONSTRAINT IF EXISTS missed_question_clears_question_index_check;
ALTER TABLE missed_question_clears ADD CONSTRAINT missed_question_clears_question_index_check
    CHECK (question_index BETWEEN 0 AND 4);

-- Which prompt wrote the quiz (StudyPrompt.QUIZ_VERSION). NULL is the first one, which asked for 2
-- questions: such a quiz with fewer than 5 is topped up in the background the next time it's opened
-- (StudyGenerator), and then gets the current version so it isn't topped up again.
ALTER TABLE video_study ADD COLUMN IF NOT EXISTS quiz_version SMALLINT
    CONSTRAINT video_study_quiz_version_range CHECK (quiz_version BETWEEN 2 AND 100);

-- When an older quiz was topped up. A top-up costs as much model time as a new quiz, so the daily
-- limit counts these as well as created_at (StudyRepository.writtenInLastDay).
ALTER TABLE video_study ADD COLUMN IF NOT EXISTS topped_up_at TIMESTAMPTZ;
CREATE INDEX IF NOT EXISTS video_study_topped_up_at_idx ON video_study (topped_up_at) WHERE topped_up_at IS NOT NULL;

-- Which version of the AI review (TopicReviewer.REVIEW_VERSION) last looked at an AI topic. NULL on
-- topics reviewed before this column existed, which counts as version 1. Raising the constant
-- re-reviews older topics at the next start, so a better catalog or prompt reaches them too.
ALTER TABLE topics ADD COLUMN IF NOT EXISTS review_version INTEGER
    CONSTRAINT topics_review_version_range CHECK (review_version BETWEEN 1 AND 1000);

-- Set by UserRepository.delete on a deleted admin's actions. Their admin_id and ip both become
-- NULL, which on its own looks exactly like a removal by the AI review (TopicReviewer logs with
-- neither), so without this the admin page would credit a person's removals to the AI.
ALTER TABLE admin_actions ADD COLUMN IF NOT EXISTS admin_deleted BOOLEAN NOT NULL DEFAULT false;

-- Quick reads from more than one source (reading/Source.java, which is the allow-list in code;
-- a new source needs both). Each topic gets one row per source. Every row from before sources
-- existed is from Wikipedia, which the default fills in. Before the wikipedia_title block below,
-- which deletes only Wikipedia rows.
ALTER TABLE topic_readings ADD COLUMN IF NOT EXISTS source TEXT NOT NULL DEFAULT 'wikipedia';
ALTER TABLE topic_readings DROP CONSTRAINT IF EXISTS topic_readings_source_valid;
ALTER TABLE topic_readings ADD CONSTRAINT topic_readings_source_valid
    CHECK (source IN ('wikipedia', 'wikibooks', 'wikiversity', 'arxiv', 'openalex'));
-- one reading per topic and source, where it used to be one per topic
DO $$
BEGIN
    IF (SELECT array_length(conkey, 1) FROM pg_constraint
        WHERE conrelid = 'topic_readings'::regclass AND contype = 'p') = 1 THEN
        ALTER TABLE topic_readings DROP CONSTRAINT topic_readings_pkey;
        ALTER TABLE topic_readings ADD CONSTRAINT topic_readings_pkey PRIMARY KEY (topic_id, source);
    END IF;
END $$;
-- A reading's own id, for other tables to point at one reading (topic_id alone no longer does).
-- Refreshes update the row in place, so the id stays. Existing rows are numbered when it's added.
ALTER TABLE topic_readings ADD COLUMN IF NOT EXISTS id BIGINT GENERATED ALWAYS AS IDENTITY;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
                   WHERE conrelid = 'topic_readings'::regclass AND conname = 'topic_readings_id_key') THEN
        ALTER TABLE topic_readings ADD CONSTRAINT topic_readings_id_key UNIQUE (id);
    END IF;
END $$;
-- arXiv papers have ids like 2301.01234 or hep-th/9812234 instead of a numeric page_id
-- (Source.ARXIV_ID), and OpenAlex works ids like W4250109367 (Source.OPENALEX_ID). The link is
-- built from it, so only these characters are allowed.
ALTER TABLE topic_readings ADD COLUMN IF NOT EXISTS item_key TEXT
    CONSTRAINT topic_readings_item_key_valid CHECK (item_key ~ '^[A-Za-z0-9./-]{1,40}$');
-- OpenAlex works each have their own license (OpenAlex's own name for it, Source.OPENALEX_LICENSES)
-- and authors to credit, and usually a year. Only OpenAlex rows have them (see found_or_not).
-- Plain text cut by OpenAlexClient: no control characters.
ALTER TABLE topic_readings ADD COLUMN IF NOT EXISTS item_license TEXT
    CONSTRAINT topic_readings_item_license_valid CHECK (item_license IN ('cc-by', 'cc-by-sa', 'cc0', 'public-domain'));
ALTER TABLE topic_readings ADD COLUMN IF NOT EXISTS authors TEXT
    CONSTRAINT topic_readings_authors_valid CHECK (char_length(authors) BETWEEN 1 AND 200 AND authors !~ '[[:cntrl:]]');
ALTER TABLE topic_readings ADD COLUMN IF NOT EXISTS published_year SMALLINT
    CONSTRAINT topic_readings_published_year_range CHECK (published_year BETWEEN 1000 AND 2200);
-- Found (title, text and the id its source links by) or not found (none of them), never half of
-- each. The wikis link by page_id, arXiv and OpenAlex by item_key; an OpenAlex work also needs its
-- license and authors, and only OpenAlex rows have those.
ALTER TABLE topic_readings DROP CONSTRAINT IF EXISTS topic_readings_found_or_not;
ALTER TABLE topic_readings ADD CONSTRAINT topic_readings_found_or_not CHECK (
    (page_id IS NULL AND item_key IS NULL AND title IS NULL AND extract IS NULL
        AND item_license IS NULL AND authors IS NULL AND published_year IS NULL)
    OR (title IS NOT NULL AND extract IS NOT NULL AND CASE
        WHEN source = 'arxiv' THEN item_key IS NOT NULL AND page_id IS NULL
            AND item_license IS NULL AND authors IS NULL AND published_year IS NULL
        WHEN source = 'openalex' THEN item_key IS NOT NULL AND page_id IS NULL
            AND item_license IS NOT NULL AND authors IS NOT NULL
        ELSE page_id IS NOT NULL AND item_key IS NULL
            AND item_license IS NULL AND authors IS NULL AND published_year IS NULL END));
-- An admin hid this one reading (one source for one topic). topics.reading_hidden (below) still
-- hides every source's reading for a topic. Refreshes update the row in place, so this stays.
ALTER TABLE topic_readings ADD COLUMN IF NOT EXISTS hidden BOOLEAN NOT NULL DEFAULT false;
-- Which version of its source's rules picked this row (reading/Source.pickerVersion). NULL on rows
-- from before this column, which counts as version 1. When a source's picker gets better, its
-- version goes up and ReadingRefresher looks those topics up again right away instead of keeping
-- the old pick for 30 days (the first time: Wikibooks and Wikiversity, version 2, 2026-12-05).
ALTER TABLE topic_readings ADD COLUMN IF NOT EXISTS picker_version SMALLINT
    CONSTRAINT topic_readings_picker_version_range CHECK (picker_version BETWEEN 1 AND 1000);

-- A wiki reading's lead picture: a freely licensed file on Wikimedia Commons (reading/CommonsImages,
-- reading/WikiImage). The browser loads it straight from upload.wikimedia.org, so the URL is held to
-- the exact shapes Commons uses there (the same pattern as WikiImage.URL), and the card always shows
-- the credit the license asks for: the artist (plain text, may be unknown), the short license name
-- and a link to the file's Commons page, built from image_file. Existing rows got theirs when the
-- wikis' picker versions went up (Wikipedia 2, Wikibooks and Wikiversity 3, 2026-12-06), at the
-- refresher's usual pace.
ALTER TABLE topic_readings ADD COLUMN IF NOT EXISTS image_url TEXT
    CONSTRAINT topic_readings_image_url_valid CHECK (char_length(image_url) <= 2000 AND image_url ~
        '^https://upload\.wikimedia\.org/wikipedia/commons/(thumb/[0-9a-f]/[0-9a-f]{2}/[A-Za-z0-9._~%-]*\.[A-Za-z]{3,4}/[0-9]{2,4}px-[A-Za-z0-9._~%-]*\.[A-Za-z]{3,4}|[0-9a-f]/[0-9a-f]{2}/[A-Za-z0-9._~%-]*\.[A-Za-z]{3,4})$');
ALTER TABLE topic_readings ADD COLUMN IF NOT EXISTS image_width SMALLINT
    CONSTRAINT topic_readings_image_width_range CHECK (image_width BETWEEN 1 AND 4000);
ALTER TABLE topic_readings ADD COLUMN IF NOT EXISTS image_height SMALLINT
    CONSTRAINT topic_readings_image_height_range CHECK (image_height BETWEEN 1 AND 4000);
ALTER TABLE topic_readings ADD COLUMN IF NOT EXISTS image_license TEXT
    CONSTRAINT topic_readings_image_license_valid CHECK (char_length(image_license) BETWEEN 1 AND 60 AND image_license !~ '[[:cntrl:]]');
ALTER TABLE topic_readings ADD COLUMN IF NOT EXISTS image_artist TEXT
    CONSTRAINT topic_readings_image_artist_valid CHECK (char_length(image_artist) BETWEEN 1 AND 150 AND image_artist !~ '[[:cntrl:]]');
-- with spaces and without "File:"; none of the characters that could change the link's path
ALTER TABLE topic_readings ADD COLUMN IF NOT EXISTS image_file TEXT
    CONSTRAINT topic_readings_image_file_valid CHECK (char_length(image_file) BETWEEN 1 AND 240 AND image_file !~ '[[:cntrl:]#<>|{}/:_]|\[|\]');
-- All of the picture or none of it (the artist may be unknown), and only on a found wiki reading.
ALTER TABLE topic_readings DROP CONSTRAINT IF EXISTS topic_readings_image_complete;
ALTER TABLE topic_readings ADD CONSTRAINT topic_readings_image_complete CHECK (
    (image_url IS NULL AND image_width IS NULL AND image_height IS NULL AND image_license IS NULL
        AND image_artist IS NULL AND image_file IS NULL)
    OR (image_url IS NOT NULL AND image_width IS NOT NULL AND image_height IS NOT NULL AND image_license IS NOT NULL
        AND image_file IS NOT NULL AND title IS NOT NULL AND source IN ('wikipedia', 'wikibooks', 'wikiversity')));

-- The Wikipedia article for a seeded topic whose name alone finds the wrong one or none (Quick
-- reads, reading/ReadingRefresher): "Space" finds the idea of space, not outer space, and
-- "Programming" is a disambiguation page. NULL means look it up by name. Only set here, never from
-- a request, and never on typed topics. No "|" because the API uses it to separate titles.
ALTER TABLE topics ADD COLUMN IF NOT EXISTS wikipedia_title TEXT
    CONSTRAINT topics_wikipedia_title_valid
        CHECK (char_length(wikipedia_title) BETWEEN 1 AND 255 AND wikipedia_title !~ '[[:cntrl:]|]');

-- Setting, changing or (by taking a name out of the list) clearing a title deletes the topic's
-- stored Wikipedia reading, so the next lookup uses the new one.
-- Checked against Wikipedia on 2026-11-30: each is a real article, not a redirect or disambiguation.
WITH wanted (name, title) AS (VALUES
    ('Space', 'Outer space'),
    ('Programming', 'Computer programming'),
    ('English', 'English studies'),
    ('AI and Data Science', 'Artificial intelligence'),
    ('Algebra 1', 'Elementary algebra'),
    ('Algebra 2', 'Algebra'),
    ('Data Structures and Algorithms', 'Data structure'),
    -- the name finds a book called "Electricity and Magnetism"
    ('Electricity and Magnetism', 'Electromagnetism'),
    ('Waves and Sound', 'Sound'),
    ('Relativity', 'Theory of relativity'),
    ('Atoms and the Periodic Table', 'Periodic table'),
    ('Stars and Galaxies', 'Star'),
    ('Weather and Climate', 'Weather'),
    ('World Cultures', 'Culture'),
    ('Spanish', 'Spanish language'),
    ('French', 'French language'),
    ('German', 'German language'),
    ('Japanese', 'Japanese language'),
    ('Fitness', 'Physical fitness'),
    ('Incident Response', 'Computer security incident management'),
    ('Security Certifications', 'List of computer security certifications')
), changed AS (
    UPDATE topics t SET wikipedia_title = (SELECT w.title FROM wanted w WHERE w.name = t.name)
    WHERE t.source = 'seeded'
      AND t.wikipedia_title IS DISTINCT FROM (SELECT w.title FROM wanted w WHERE w.name = t.name)
    RETURNING t.id
)
DELETE FROM topic_readings WHERE source = 'wikipedia' AND topic_id IN (SELECT id FROM changed);

-- Kinds of admin action added since admin_actions first shipped: rewriting a reported quiz,
-- dismissing its reports, refreshing, hiding or unhiding a topic's Quick read, and approving a
-- typed topic the AI review held back, rewriting a bad flashcard set, hiding a Quick read's
-- Commons picture or allowing it again (blocked_commons_files), and rewriting a reading's Quick
-- check questions.
ALTER TABLE admin_actions DROP CONSTRAINT IF EXISTS admin_actions_action_check;
ALTER TABLE admin_actions ADD CONSTRAINT admin_actions_action_check CHECK (action IN (
    'ban_user', 'unban_user', 'ban_video', 'unban_video', 'remove_topic',
    'rewrite_quiz', 'dismiss_quiz_reports', 'refresh_reading', 'hide_reading', 'unhide_reading',
    'approve_topic', 'rewrite_flashcards', 'hide_picture', 'allow_picture', 'rewrite_quick_checks'));

-- An admin hid every Quick read of this topic, from all sources (SECURITY.md gap 22): none is
-- shown until they unhide it. On the topic, not on topic_readings, because a topic's Wikipedia row
-- is deleted when its wikipedia_title changes (above), and it covers sources not looked up yet.
-- topic_readings.hidden hides one source's reading instead. ReadingRefresher
-- still refreshes a hidden topic, so the admin can see whether a fresh copy is fine to unhide.
ALTER TABLE topics ADD COLUMN IF NOT EXISTS reading_hidden BOOLEAN NOT NULL DEFAULT false;

-- An admin asked for this reading to be looked up again. ReadingRefresher takes these first on
-- its next run and clears the flag when it saves the new copy. Never fetched from the admin's
-- request, so the admin page can't be used to flood Wikipedia.
ALTER TABLE topic_readings ADD COLUMN IF NOT EXISTS refresh_requested BOOLEAN NOT NULL DEFAULT false;

-- A typed topic the AI review couldn't clear: the model's replies were unusable, or a re-review
-- flagged a topic that had already passed (TopicReviewer). It stays out of the shared catalog
-- until an admin approves or removes it (SECURITY.md gap 17).
ALTER TABLE topics ADD COLUMN IF NOT EXISTS held_for_admin BOOLEAN NOT NULL DEFAULT false;

-- Whether everyone can see the topic (SECURITY.md gap 17). A typed topic is only seen by the
-- people who follow it until the AI review passes it, so a harmful name isn't in the shared
-- catalog while it waits. Computed by the database so every query uses the same rule and a code
-- path can't set it by mistake (TopicRepository, VideoRepository, ReadingRepository).
ALTER TABLE topics ADD COLUMN IF NOT EXISTS listed BOOLEAN
    GENERATED ALWAYS AS (source = 'seeded' OR (reviewed_at IS NOT NULL AND NOT held_for_admin)) STORED;

-- "Show me on the leaderboard" on the Account page (SECURITY.md gap 15). A hidden user isn't on
-- the board anyone else sees; they still see their own place (LeaderboardRepository).
ALTER TABLE users ADD COLUMN IF NOT EXISTS show_on_leaderboard BOOLEAN NOT NULL DEFAULT true;

-- The daily goal picked on the Account page: learning actions per UTC day (goal/DailyGoal has the
-- four choices and docs/api.md "Daily goal API" says what counts). Everyone starts on Regular (5).
ALTER TABLE users ADD COLUMN IF NOT EXISTS daily_goal SMALLINT NOT NULL DEFAULT 5;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
                   WHERE conrelid = 'users'::regclass AND conname = 'users_daily_goal_allowed') THEN
        ALTER TABLE users ADD CONSTRAINT users_daily_goal_allowed CHECK (daily_goal IN (3, 5, 10, 20));
    END IF;
END $$;

-- Streak freezes the user is holding (progress/StreakFreezes): one is earned each time the streak
-- reaches a multiple of 7 days, at most 2 held. A missed day spends one, so the streak goes on.
ALTER TABLE quiz_streaks ADD COLUMN IF NOT EXISTS freezes_held SMALLINT NOT NULL DEFAULT 0;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
                   WHERE conrelid = 'quiz_streaks'::regclass AND conname = 'quiz_streaks_freezes_held_range') THEN
        ALTER TABLE quiz_streaks ADD CONSTRAINT quiz_streaks_freezes_held_range CHECK (freezes_held BETWEEN 0 AND 2);
    END IF;
END $$;


-- =================================================================================================
-- Flashcards
-- =================================================================================================

-- After "Changes to existing tables", because flashcard_sets points at topic_readings.id, which is
-- added there.

-- The flashcards the LLM wrote from one Quick read (one row of topic_readings: one per topic and
-- source), written in the background by flashcards/FlashcardWriter and shared by everyone: the
-- feed's Flashcards cards draw from them. reading_id is UNIQUE, so a reading has at most one set,
-- and the unique index also serves the foreign key. Refreshes update a reading in place, so its id
-- stays; a set whose title no longer matches its reading's (the row now holds another page or
-- paper) isn't shown, and the writer replaces it. Deleting the reading or its topic deletes the
-- set, and with it everyone's saved copies of its cards.
CREATE TABLE IF NOT EXISTS flashcard_sets (
    id               BIGSERIAL   PRIMARY KEY,
    reading_id       BIGINT      NOT NULL UNIQUE REFERENCES topic_readings (id) ON DELETE CASCADE,
    -- the reading's title when it was written, so a stale set can be spotted and a deck can say
    -- where a card came from
    title            TEXT        NOT NULL CHECK (char_length(title) BETWEEN 1 AND 300 AND title !~ '[[:cntrl:]]'),
    -- which Ollama model wrote it, so old ones can be found if we switch models
    model            TEXT        NOT NULL CHECK (char_length(model) BETWEEN 1 AND 100),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- for the daily generation limit (rows from the last 24 hours) and the admin list (newest first)
CREATE INDEX IF NOT EXISTS flashcard_sets_created_at_idx ON flashcard_sets (created_at);

-- One card of a set, in the order the model wrote them. LLM output is untrusted: FlashcardParser
-- checks every card before saving (FlashcardParser.MAX_FRONT and MAX_BACK), and the frontend shows
-- it as plain text only. The unique key also serves the set_id foreign key.
CREATE TABLE IF NOT EXISTS flashcards (
    id       BIGSERIAL PRIMARY KEY,
    set_id   BIGINT    NOT NULL REFERENCES flashcard_sets (id) ON DELETE CASCADE,
    -- FlashcardParser.MAX_CARDS is 10
    position SMALLINT  NOT NULL CHECK (position BETWEEN 0 AND 9),
    front    TEXT      NOT NULL CHECK (char_length(front) BETWEEN 1 AND 150 AND front !~ '[[:cntrl:]]'),
    back     TEXT      NOT NULL CHECK (char_length(back) BETWEEN 1 AND 300 AND back !~ '[[:cntrl:]]'),
    CONSTRAINT flashcards_one_per_position UNIQUE (set_id, position)
);

-- "My flashcards": the cards each user added to their own deck, and where each is in the Leitner
-- boxes (flashcards/Leitner). Private to the user; at most DeckRepository.MAX_CARDS (500) each,
-- checked under a lock on the user row. Deleting the account or the card's set deletes these.
CREATE TABLE IF NOT EXISTS user_flashcards (
    user_id     BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    card_id     BIGINT      NOT NULL REFERENCES flashcards (id) ON DELETE CASCADE,
    box         SMALLINT    NOT NULL DEFAULT 1 CHECK (box BETWEEN 1 AND 5),
    due_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    reviewed_at TIMESTAMPTZ,
    added_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, card_id)
);

-- for the cascade when a set is rewritten or its reading deleted (the primary key starts with user_id)
CREATE INDEX IF NOT EXISTS user_flashcards_card_id_idx ON user_flashcards (card_id);
-- the deck list reads one user's cards soonest due first
CREATE INDEX IF NOT EXISTS user_flashcards_due_idx ON user_flashcards (user_id, due_at);


-- =================================================================================================
-- Topic mastery
-- =================================================================================================

-- Earned levels per topic (mastery/MasteryRepository; the rules are in MasteryRules and in
-- docs/api.md "Topic mastery API"). Level 1 isn't stored: it comes from quiz_attempts (the first
-- right first answer in a topic), and so does the progress toward the next checkpoint. A row only
-- appears when a checkpoint in the topic finishes: a pass sets the new level, a fail keeps the
-- level and sets last_failed_at, which starts the 1 hour wait. Levels are never taken away.
-- Private to the user; deleting the account or the topic deletes these.
CREATE TABLE IF NOT EXISTS topic_mastery (
    user_id          BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    topic_id         INT         NOT NULL REFERENCES topics (id) ON DELETE CASCADE,
    -- MasteryRules.MAX_LEVEL is 5
    level            SMALLINT    NOT NULL CHECK (level BETWEEN 1 AND 5),
    -- right answers count toward the next checkpoint from here
    level_reached_at TIMESTAMPTZ NOT NULL,
    last_failed_at   TIMESTAMPTZ,
    PRIMARY KEY (user_id, topic_id)
);

-- for the cascade when a topic is removed (the primary key starts with user_id)
CREATE INDEX IF NOT EXISTS topic_mastery_topic_id_idx ON topic_mastery (topic_id);

-- One 5-question test between two levels. Open while finished_at is NULL, for 30 minutes at most
-- (MasteryRules.CHECKPOINT_TIME). result says how it ended: passed or failed (at most one wrong
-- passes), expired (time ran out with nothing answered, so no wait), or void (every question was
-- dropped because its quiz was deleted, so neither).
CREATE TABLE IF NOT EXISTS mastery_checkpoints (
    id          BIGSERIAL   PRIMARY KEY,
    user_id     BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    topic_id    INT         NOT NULL REFERENCES topics (id) ON DELETE CASCADE,
    -- the level it leads up from; there's nothing past 5. Replaced below the table once placements
    -- came (mastery_checkpoints_from_level_check), since those start from 0.
    from_level  SMALLINT    NOT NULL CHECK (from_level BETWEEN 1 AND 4),
    started_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at  TIMESTAMPTZ NOT NULL,
    finished_at TIMESTAMPTZ,
    result      TEXT        CHECK (result IN ('passed', 'failed', 'expired', 'void')),
    CONSTRAINT mastery_checkpoints_finished_has_result CHECK ((finished_at IS NULL) = (result IS NULL)),
    CONSTRAINT mastery_checkpoints_time CHECK (expires_at > started_at AND expires_at <= started_at + interval '1 hour')
);

-- One open checkpoint per user. The repository already takes turns on a lock of the user's row;
-- this makes it hold even for a code path that forgets.
CREATE UNIQUE INDEX IF NOT EXISTS mastery_checkpoints_one_open ON mastery_checkpoints (user_id) WHERE finished_at IS NULL;
-- the 10-a-day limit counts one user's recent starts; also serves the user_id foreign key
CREATE INDEX IF NOT EXISTS mastery_checkpoints_user_started_idx ON mastery_checkpoints (user_id, started_at);
-- for the cascade when a topic is removed
CREATE INDEX IF NOT EXISTS mastery_checkpoints_topic_id_idx ON mastery_checkpoints (topic_id);

-- Placement checkpoints ("Already know a topic?", MasteryRules.PLACEMENT_LEVEL): a test-out for a
-- followed topic at level 0 or 1 whose pass goes straight to level 2. kind tells the two apart;
-- every checkpoint from before placements is a level one, which the default fills in. A placement
-- starts from level 0 (no level yet) or 1, so the from_level CHECK written inline above (1-4) is
-- replaced with one that knows the kind.
ALTER TABLE mastery_checkpoints ADD COLUMN IF NOT EXISTS kind TEXT NOT NULL DEFAULT 'level'
    CONSTRAINT mastery_checkpoints_kind_valid CHECK (kind IN ('level', 'placement'));
ALTER TABLE mastery_checkpoints DROP CONSTRAINT IF EXISTS mastery_checkpoints_from_level_check;
ALTER TABLE mastery_checkpoints ADD CONSTRAINT mastery_checkpoints_from_level_check CHECK (
    (kind = 'level' AND from_level BETWEEN 1 AND 4) OR (kind = 'placement' AND from_level BETWEEN 0 AND 1));

-- A checkpoint's questions point into a video's quiz (like quiz_attempts) and hold the answer once
-- given. The answer key stays in video_study and is read when grading, never copied here. It
-- references video_study, so a quiz deleted mid-checkpoint (rewritten or banned) takes its
-- question out with it, and the checkpoint is graded on what's left.
CREATE TABLE IF NOT EXISTS mastery_checkpoint_questions (
    checkpoint_id  BIGINT      NOT NULL REFERENCES mastery_checkpoints (id) ON DELETE CASCADE,
    -- MasteryRules.CHECKPOINT_QUESTIONS is 5
    position       SMALLINT    NOT NULL CHECK (position BETWEEN 0 AND 4),
    youtube_id     TEXT        NOT NULL REFERENCES video_study (youtube_id) ON DELETE CASCADE,
    -- same ranges as quiz_attempts
    question_index SMALLINT    NOT NULL CHECK (question_index BETWEEN 0 AND 4),
    choice         SMALLINT    CHECK (choice BETWEEN 0 AND 3),
    correct        BOOLEAN,
    answered_at    TIMESTAMPTZ,
    PRIMARY KEY (checkpoint_id, position),
    CONSTRAINT mastery_checkpoint_questions_once UNIQUE (checkpoint_id, youtube_id, question_index),
    -- answered all at once or not at all
    CONSTRAINT mastery_checkpoint_questions_answer CHECK (
        (choice IS NULL) = (correct IS NULL) AND (choice IS NULL) = (answered_at IS NULL))
);

-- for the cascade when a quiz is deleted (the primary key starts with checkpoint_id)
CREATE INDEX IF NOT EXISTS mastery_checkpoint_questions_youtube_id_idx ON mastery_checkpoint_questions (youtube_id);


-- =================================================================================================
-- Daily goal and streak freezes
-- =================================================================================================

-- Today's learning actions (goal/LearningActions) are counted from rows other tables already keep
-- with a time: right first answers (quiz_attempts), cleared Review retries (missed_question_clears)
-- and right checkpoint answers (mastery_checkpoint_questions). A flashcard review only moves its
-- card's box and keeps the latest time, so reviews are counted here, in the same transaction as the
-- review (DeckRepository.review). Only today's row matters: older ones are deleted on the next
-- review. Private; deleted with the account.
CREATE TABLE IF NOT EXISTS flashcard_review_days (
    user_id BIGINT  NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    -- a UTC day, like the streak
    day     DATE    NOT NULL,
    reviews INTEGER NOT NULL CHECK (reviews >= 1),
    PRIMARY KEY (user_id, day)
);

-- The days a streak freeze was spent on (progress/StreakFreezes), so the page can say "Freeze used
-- on Dec 5". The primary key makes a day impossible to freeze twice. Deleted with the account.
CREATE TABLE IF NOT EXISTS streak_freezes_used (
    user_id BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    day     DATE   NOT NULL,
    PRIMARY KEY (user_id, day)
);


-- =================================================================================================
-- Quick checks
-- =================================================================================================

-- Multiple-choice questions the LLM wrote from one Quick read, for the feed's Quick check cards.
-- Written in the background by quickcheck/QuickCheckWriter and shared by everyone, like
-- flashcard_sets: one set per reading, stale when its title no longer matches the reading's (the
-- row now holds another page or paper) or when prompt_version is older than the writer's
-- (QuickCheckPrompt.VERSION), and then written again. Deleting the reading or its topic deletes
-- the set, its questions and everyone's answers to them.
CREATE TABLE IF NOT EXISTS quick_check_sets (
    id             BIGSERIAL   PRIMARY KEY,
    reading_id     BIGINT      NOT NULL UNIQUE REFERENCES topic_readings (id) ON DELETE CASCADE,
    title          TEXT        NOT NULL CHECK (char_length(title) BETWEEN 1 AND 300 AND title !~ '[[:cntrl:]]'),
    model          TEXT        NOT NULL CHECK (char_length(model) BETWEEN 1 AND 100),
    prompt_version SMALLINT    NOT NULL CHECK (prompt_version >= 1),
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- for the daily generation limit (rows from the last 24 hours) and the admin list (newest first)
CREATE INDEX IF NOT EXISTS quick_check_sets_created_at_idx ON quick_check_sets (created_at);

-- One question of a set. LLM output is untrusted: QuickCheckParser checks every field before
-- saving (the same lengths as these CHECKs), and the frontend shows it as plain text only. The
-- options are already shuffled; answer_index and the explanation never leave the server until
-- someone has answered. The unique key also serves the set_id foreign key.
CREATE TABLE IF NOT EXISTS quick_checks (
    id           BIGSERIAL PRIMARY KEY,
    set_id       BIGINT    NOT NULL REFERENCES quick_check_sets (id) ON DELETE CASCADE,
    -- QuickCheckParser.MAX_QUESTIONS is 3
    position     SMALLINT  NOT NULL CHECK (position BETWEEN 0 AND 2),
    question     TEXT      NOT NULL CHECK (char_length(question) BETWEEN 1 AND 300 AND question !~ '[[:cntrl:]]'),
    option_0     TEXT      NOT NULL CHECK (char_length(option_0) BETWEEN 1 AND 200 AND option_0 !~ '[[:cntrl:]]'),
    option_1     TEXT      NOT NULL CHECK (char_length(option_1) BETWEEN 1 AND 200 AND option_1 !~ '[[:cntrl:]]'),
    option_2     TEXT      NOT NULL CHECK (char_length(option_2) BETWEEN 1 AND 200 AND option_2 !~ '[[:cntrl:]]'),
    option_3     TEXT      NOT NULL CHECK (char_length(option_3) BETWEEN 1 AND 200 AND option_3 !~ '[[:cntrl:]]'),
    answer_index SMALLINT  NOT NULL CHECK (answer_index BETWEEN 0 AND 3),
    explanation  TEXT      NOT NULL CHECK (char_length(explanation) BETWEEN 1 AND 500 AND explanation !~ '[[:cntrl:]]'),
    CONSTRAINT quick_checks_one_per_position UNIQUE (set_id, position),
    -- two options that read the same would make the question unanswerable
    CONSTRAINT quick_checks_options_differ CHECK (
        lower(option_0) NOT IN (lower(option_1), lower(option_2), lower(option_3))
        AND lower(option_1) NOT IN (lower(option_2), lower(option_3))
        AND lower(option_2) <> lower(option_3))
);

-- Each signed-in user's answer to a Quick check: practice only, never points or the leaderboard.
-- The primary key keeps one row per user and question. choice, correct and answered_at are the
-- first answer and never change, so a right first answer counts toward the daily goal once ever
-- (goal/LearningActions); answering again only moves last_answered_at, which keeps the question out
-- of that user's feed for a while (QuickCheckRepository.ANSWERED_RECENTLY). Private; deleted with
-- the account or the question.
CREATE TABLE IF NOT EXISTS quick_check_answers (
    user_id          BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    check_id         BIGINT      NOT NULL REFERENCES quick_checks (id) ON DELETE CASCADE,
    choice           SMALLINT    NOT NULL CHECK (choice BETWEEN 0 AND 3),
    correct          BOOLEAN     NOT NULL,
    answered_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_answered_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, check_id),
    CONSTRAINT quick_check_answers_times CHECK (last_answered_at >= answered_at)
);

-- for the cascade when a set is rewritten or its reading deleted (the primary key starts with user_id)
CREATE INDEX IF NOT EXISTS quick_check_answers_check_id_idx ON quick_check_answers (check_id);
-- the daily goal counts one user's right answers on one day
CREATE INDEX IF NOT EXISTS quick_check_answers_goal_idx ON quick_check_answers (user_id, answered_at) WHERE correct;


-- =================================================================================================
-- Question types in video quizzes
-- =================================================================================================

-- A quiz question is multiple choice, true/false or fill in the blank (StudyMaterial.Type). All
-- are answered by picking an option, so quiz_attempts.choice and mastery_checkpoint_questions.choice
-- stay 0-3. The type is in each question's JSON as "type"; no type means multiple choice, which is
-- what every quiz from before types is. This backs up StudyParser: an unknown type, a true/false
-- question without exactly 2 options, or another question without exactly 4 can't be saved.
-- NOT VALID, so rows already saved aren't re-read on every startup (StudyParser always made them
-- 4-option multiple choice); every insert and update is still checked. jsonb_path_exists without
-- _tz is immutable, so it can be used in a CHECK.
ALTER TABLE video_study DROP CONSTRAINT IF EXISTS video_study_question_types;
ALTER TABLE video_study ADD CONSTRAINT video_study_question_types CHECK (
    NOT jsonb_path_exists(questions, '$[*].type ? (@.type() != "string"
        || !(@ == "multiple_choice" || @ == "true_false" || @ == "fill_blank"))')
    AND NOT jsonb_path_exists(questions, '$[*] ? (@.type == "true_false" && @.options.size() != 2)')
    AND NOT jsonb_path_exists(questions, '$[*] ? ((!exists(@.type) || @.type != "true_false")
        && @.options.size() != 4)')
) NOT VALID;


-- =================================================================================================
-- Cleanup
-- =================================================================================================

-- Things older databases still have that this schema no longer wants. Each line is a no-op on a
-- new database. Remove a line once every database has run it (no harm in leaving it either).

-- Replaced by quiz_attempts_scores_idx, which also carries the columns the leaderboard sums.
DROP INDEX IF EXISTS quiz_attempts_answered_at_idx;
-- The saved_videos primary key already covers it, so it only made every save write one more index.
DROP INDEX IF EXISTS saved_videos_user_id_idz;
-- No query could use it (see topic_readings).
DROP INDEX IF EXISTS topic_readings_fetched_at_idx;
-- Flashcards used to be written per video too. They're only written from Quick reads now, so the
-- video sets go (their cards and everyone's saved copies with them, ON DELETE CASCADE), then the
-- columns that only video sets needed. Dropping a column drops the CHECKs that name it.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_name = 'flashcard_sets' AND column_name = 'youtube_id') THEN
        DELETE FROM flashcard_sets WHERE youtube_id IS NOT NULL;
    END IF;
END $$;
ALTER TABLE flashcard_sets DROP COLUMN IF EXISTS youtube_id;
ALTER TABLE flashcard_sets DROP COLUMN IF EXISTS source;
ALTER TABLE flashcard_sets ALTER COLUMN reading_id SET NOT NULL;
