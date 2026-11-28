-- "Review what you missed" (review/MissedQuestionRepository).
--
-- The missed list itself isn't stored: it's read from quiz_attempts (wrong first answers). This
-- table only remembers which of those a user has since retried correctly, so quiz_attempts, the
-- points and the leaderboard are never touched by a retry.


-- =================================================================================================
-- Missed questions
-- =================================================================================================

-- One row per question a user cleared. The primary key makes clearing race-safe: parallel correct
-- retries can't insert twice (the repository uses ON CONFLICT DO NOTHING on it). Private to its user.
--
-- References video_study, not videos: when a quiz is deleted (banned video, or rewritten), its
-- clears go with it, just like the old answers are detached from it in quiz_attempts.
CREATE TABLE missed_question_clears (
    user_id        BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    youtube_id     TEXT        NOT NULL REFERENCES video_study (youtube_id) ON DELETE CASCADE,
    -- same range as quiz_attempts.question_index: at most 3 questions a quiz
    question_index SMALLINT    NOT NULL CHECK (question_index BETWEEN 0 AND 2),
    cleared_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, youtube_id, question_index)
);

-- The list only needs the primary key (and finds the user's misses through
-- quiz_attempts_one_per_question, which starts with user_id). This one is for the cascade: an admin
-- removing a topic deletes every quiz under it, and each delete looks its clears up by youtube_id.
CREATE INDEX missed_question_clears_youtube_id_idx ON missed_question_clears (youtube_id);
