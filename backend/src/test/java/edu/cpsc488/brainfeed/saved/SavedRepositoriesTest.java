package edu.cpsc488.brainfeed.saved;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.db.TestDatabase;
import edu.cpsc488.brainfeed.feed.Video;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The study notebook's two repositories, against the real test database (see TestDatabase).
class SavedRepositoriesTest {

    SavedVideoRepository saved;
    StudyNoteRepository notes;
    long user;
    long other;

    @BeforeEach
    void setUp() {
        saved = new SavedVideoRepository(TestDatabase.get());
        notes = new StudyNoteRepository(TestDatabase.get());
        TestDatabase.reset();
        user = TestDatabase.addUser("testuser");
        other = TestDatabase.addUser("otheruser");
        int math = TestDatabase.topicId("Math");
        TestDatabase.addVideo("video000001", math);
        TestDatabase.addVideo("video000002", math);
    }

    @Test
    void savingIsPerUserAndRepeatable() {
        assertTrue(saved.save(user, "video000001"));
        assertTrue(saved.save(user, "video000001"));
        assertEquals(List.of("video000001"), saved.findByUser(user).stream().map(Video::youtubeId).toList());
        assertTrue(saved.findByUser(other).isEmpty());
    }

    @Test
    void savedVideosComeBackNewestFirstWithTheirLength() {
        TestDatabase.exec("UPDATE videos SET duration_seconds = 754 WHERE youtube_id = 'video000002'");
        saved.save(user, "video000001");
        saved.save(user, "video000002");
        TestDatabase.exec("UPDATE saved_videos SET saved_at = now() - interval '1 hour' WHERE youtube_id = 'video000001'");
        List<Video> mine = saved.findByUser(user);
        assertEquals(List.of("video000002", "video000001"), mine.stream().map(Video::youtubeId).toList());
        assertEquals(Integer.valueOf(754), mine.get(0).durationSeconds());
        assertNull(mine.get(1).durationSeconds());
    }

    @Test
    void onlyVideosWeHaveCanBeSaved() {
        assertFalse(saved.save(user, "unknown0001"));
    }

    @Test
    void removingOnlyAffectsYourOwnCopy() {
        saved.save(user, "video000001");
        saved.save(other, "video000001");
        saved.remove(user, "video000001");
        assertTrue(saved.findByUser(user).isEmpty());
        assertEquals(1, saved.findByUser(other).size());
    }

    @Test
    void atMost500EvenWithParallelSaves() throws Exception {
        // fill to one under the limit directly, then race several saves for the last spot
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < SavedVideoRepository.MAX_SAVED_VIDEOS + 9; i++) {
            String id = String.format("fill%07d", i);
            TestDatabase.addVideo(id, TestDatabase.topicId("Math"));
            ids.add(id);
        }
        TestDatabase.exec("INSERT INTO saved_videos (user_id, youtube_id) SELECT ?, youtube_id FROM videos "
                + "WHERE youtube_id LIKE 'fill%' ORDER BY youtube_id LIMIT ?", user, SavedVideoRepository.MAX_SAVED_VIDEOS - 1);
        List<String> rest = ids.subList(SavedVideoRepository.MAX_SAVED_VIDEOS - 1, ids.size());
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<?>> results = new ArrayList<>();
            for (String id : rest) {
                results.add(pool.submit(() -> {
                    try {
                        saved.save(user, id);
                    } catch (ApiException e) {
                        // full
                    }
                }));
            }
            for (Future<?> result : results) {
                result.get();
            }
        } finally {
            pool.shutdown();
        }
        assertEquals(SavedVideoRepository.MAX_SAVED_VIDEOS, TestDatabase.number("SELECT count(*) FROM saved_videos WHERE user_id = ?", user));
        assertEquals(409, assertThrows(ApiException.class, () -> saved.save(user, "video000001")).status());
    }

    @Test
    void notesNeedANotebookEntryOfYourOwn() {
        assertTrue(notes.save(user, "video000001", "SYN, SYN/ACK, ACK").isEmpty());
        saved.save(other, "video000001");
        // their entry doesn't let me write a note
        assertTrue(notes.save(user, "video000001", "mine").isEmpty());
        saved.save(user, "video000001");
        assertEquals("mine", notes.save(user, "video000001", "mine").orElseThrow().note());
    }

    @Test
    void notesArePrivate() {
        saved.save(user, "video000001");
        saved.save(other, "video000001");
        notes.save(user, "video000001", "my note");
        notes.save(other, "video000001", "their note");
        assertEquals(List.of("my note"), notes.list(user).stream().map(StudyNote::note).toList());
        assertEquals(List.of("their note"), notes.list(other).stream().map(StudyNote::note).toList());
    }

    @Test
    void editingANoteReplacesIt() {
        saved.save(user, "video000001");
        notes.save(user, "video000001", "first");
        notes.save(user, "video000001", "second");
        assertEquals(List.of("second"), notes.list(user).stream().map(StudyNote::note).toList());
    }

    @Test
    void removingTheVideoRemovesItsNote() {
        saved.save(user, "video000001");
        notes.save(user, "video000001", "note");
        saved.remove(user, "video000001");
        assertTrue(notes.list(user).isEmpty());
    }

    @Test
    void theDatabaseCapsNoteLength() {
        saved.save(user, "video000001");
        assertThrows(RuntimeException.class, () -> notes.save(user, "video000001", "a".repeat(2001)));
    }

    @Test
    void aNoteSavedWhileItsVideoIsBeingRemovedIsNotFound() throws Exception {
        saved.save(user, "video000001");
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection remover = TestDatabase.get().getConnection()) {
            remover.setAutoCommit(false);
            try (PreparedStatement delete = remover.prepareStatement(
                    "DELETE FROM saved_videos WHERE user_id = ? AND youtube_id = 'video000001'")) {
                delete.setLong(1, user);
                delete.executeUpdate();
            }
            Future<Optional<StudyNote>> saving = pool.submit(() -> notes.save(user, "video000001", "Too late"));
            // wait until the save is really blocked on the removal before letting it finish
            while (TestDatabase.number("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' "
                    + "AND datname = current_database()") == 0) {
                assertFalse(saving.isDone(), "the save should wait for the removal");
                Thread.onSpinWait();
            }
            remover.commit();
            assertTrue(saving.get(10, TimeUnit.SECONDS).isEmpty());
        } finally {
            pool.shutdown();
        }
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM study_notes"));
    }
}
