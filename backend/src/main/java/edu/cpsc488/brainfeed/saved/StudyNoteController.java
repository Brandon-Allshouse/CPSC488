package edu.cpsc488.brainfeed.saved;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.RequestLimit;
import edu.cpsc488.brainfeed.RequestBodies;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.User;
import edu.cpsc488.brainfeed.feed.FeedController;
import edu.cpsc488.brainfeed.learning.LearningProgressService;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * The user's private notes on Study notebook videos (/api/me/study-notes). The user always comes
 * from the session cookie. App.java's CSRF, JSON and size checks apply as usual.
 */
public class StudyNoteController {
    // Same limit as study_notes_length in R__schema.sql and lib/studyNotebook.ts. Even with every
    // character JSON-escaped, a full note fits App.java's 16 KB request limit.
    static final int MAX_NOTE_LENGTH = 2000;
    private final StudyNoteRepository notes;
    private final Function<Context, Optional<User>> currentUser;
    // Same numbers as the feed's reads and writes (see FeedController), counted per controller.
    private final RequestLimit readLimit = RequestLimit.perIp("study_notes_reads_rate_limited",
            FeedController.READS_PER_IP_PER_MINUTE, FeedController.SLOW_DOWN);
    private final RequestLimit writeLimit = RequestLimit.perIpAndUser("study_notes_writes_rate_limited",
            FeedController.WRITES_PER_IP_PER_MINUTE, FeedController.WRITES_PER_USER_PER_MINUTE,
            FeedController.SLOW_DOWN_CHANGES);

    /** Wired up in App; the user comes from the session cookie. */
    public StudyNoteController(StudyNoteRepository notes, AuthController auth) {
        this(notes, auth::currentUser);
    }

    /** Lets tests stand in for the session lookup. */
    StudyNoteController(StudyNoteRepository notes, Function<Context, Optional<User>> currentUser) {
        this.notes = notes;
        this.currentUser = currentUser;
    }

    /** Adds the list and save routes. */
    public void register(RoutesConfig routes) {
        routes.get("/api/me/study-notes", this::handleList);
        routes.put("/api/me/study-notes/{youtubeId}", this::handleSave);
    }

    /** The logged-in user, or a 401. */
    private User requireUser(Context context) {
        return currentUser.apply(context).orElseThrow(ApiException::notLoggedIn);
    }

    // Counted before the session lookup and the input checks, so a flood of junk is limited too.
    private User requireWriter(Context context) {
        String ipKey = writeLimit.checkIp(context);
        User user = requireUser(context);
        writeLimit.checkUser(context, ipKey, user.id());
        return user;
    }

    /** GET /api/me/study-notes: {notes}, every note the user wrote, newest edit first. */
    private void handleList(Context context) {
        readLimit.checkIp(context);
        User user = requireUser(context);
        context.json(Map.of("notes", notes.list(user.id())));
    }

    /** PUT /api/me/study-notes/{youtubeId}: body must be exactly {"note": "..."}. Returns the saved note. */
    private void handleSave(Context context) {
        User user = requireWriter(context);
        String youtubeId = FeedController.checkYoutubeId(context.pathParam("youtubeId"));
        JsonNode body = RequestBodies.parse(context, JsonNode.class);
        if (!body.isObject() || body.size() != 1 || !body.has("note") || !body.get("note").isTextual()) {
            throw ApiException.badRequest("Send a note as text.");
        }
        String text = checkNote(body.get("note").textValue());
        StudyNote saved = notes.save(user.id(), youtubeId, text)
                .orElseThrow(() -> ApiException.notFound(LearningProgressService.NOT_IN_NOTEBOOK));
        context.json(Map.of("note", saved));
    }

    /** Up to 2,000 characters with no NUL (Postgres text can't hold it). Blank becomes empty. */
    static String checkNote(String note) {
        if (note == null || note.length() > MAX_NOTE_LENGTH || note.indexOf('\0') >= 0) {
            throw ApiException.badRequest("Notes must be text of at most " + MAX_NOTE_LENGTH + " characters.");
        }
        return note.isBlank() ? "" : note;
    }
}
