-- Indexes for slow spots found by EXPLAIN ANALYZE on a copy seeded with 2,000 users, 20,000
-- videos and 100,000 quiz answers. See docs/database.md, "Indexes".


-- Foreign keys need an index on the referencing column, or every delete of the parent row scans
-- the whole child table. These four tables only had a (user_id, youtube_id) key, which can't be
-- searched by youtube_id alone. Banning a video or removing a topic deletes videos, and each one
-- scanned all of them: removing a topic with 10 videos took 180 ms, and a subject with hundreds
-- of videos would hold its locks for seconds.
CREATE INDEX user_video_feedback_youtube_id_idx ON user_video_feedback (youtube_id);
CREATE INDEX watch_history_youtube_id_idx       ON watch_history (youtube_id);
CREATE INDEX saved_videos_youtube_id_idx        ON saved_videos (youtube_id);
-- Deleting a quiz sets youtube_id to NULL on its answers, which needs this too.
CREATE INDEX quiz_attempts_youtube_id_idx       ON quiz_attempts (youtube_id);

-- The same for topics, plus the "how many people follow this topic" lookups: the admin AI topics
-- list (one count per row), FeedRefresher.dueForRefresh, and removing a topic. The primary key
-- starts with user_id, so these all scanned every user's interests.
CREATE INDEX user_interests_topic_id_idx ON user_interests (topic_id);

-- "Review what you missed" lists one user's wrong answers newest first. Without this it walked
-- the answered_at index past everyone else's answers until it found 200 of theirs.
CREATE INDEX quiz_attempts_missed_idx ON quiz_attempts (user_id, answered_at DESC, id DESC) WHERE NOT correct;

-- The leaderboard sums points by user since a date. Carrying user_id, points and correct in the
-- answered_at index lets the weekly board read only the index instead of every matching row.
-- It replaces the plain answered_at index, which nothing else uses, so answers don't pay for two.
CREATE INDEX quiz_attempts_scores_idx ON quiz_attempts (answered_at) INCLUDE (user_id, points, correct);
DROP INDEX quiz_attempts_answered_at_idx;

-- The primary key (user_id, youtube_id) already finds a user's saved videos, so this copy only
-- made every save and removal write one more index.
DROP INDEX saved_videos_user_id_idz;
