package edu.cpsc488.brainfeed.study;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.ClientIp;
import edu.cpsc488.brainfeed.RequestBodies;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.LoginRateLimiter;
import edu.cpsc488.brainfeed.auth.SecurityLog;
import edu.cpsc488.brainfeed.auth.User;
import edu.cpsc488.brainfeed.feed.FeedController;
import edu.cpsc488.brainfeed.feed.NumberInput;
import edu.cpsc488.brainfeed.progress.QuizAttemptRepository;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * A video's summary and quiz (see "Study API" and "How scoring works" in docs/api.md).
 * <ul>
 *   <li>GET /api/videos/{youtubeId}/study: the summary and the questions, without the answers.</li>
 *   <li>POST /api/videos/{youtubeId}/study/answers: checks one answer here on the server and only
 *       then says which option was right. A signed-in user's first answer to each question is
 *       saved and scored; guests just find out if they were right.</li>
 * </ul>
 *
 * <p>Both are public, like the feed, so guests get summaries too. Asking for a summary that
 * doesn't exist yet starts writing it; {@link StudyGenerator} keeps that bounded.
 */
public class StudyController {

    // Answering takes reading a question and clicking, so 30 a minute is far more than a person
    // does. It stops a script from hammering the endpoint. The IP limit is higher because a class
    // on one network shares an IP.
    static final int ANSWERS_PER_USER_PER_MINUTE = 30;
    static final int ANSWERS_PER_IP_PER_MINUTE = 120;
    static final String NO_QUIZ_YET = "This video has no quiz yet.";
    public static final String ANSWERING_TOO_FAST = "You're answering very fast. Wait a minute and try again.";

    /**
     * The answer body: {"question": 0-4, "choice": 0-3, or 0-1 on a true/false question}. Read as
     * JSON nodes so "1", 1.5 and null are refused.
     */
    record AnswerRequest(JsonNode question, JsonNode choice) {
    }

    private final StudyGenerator generator;
    private final StudyRepository repository;
    private final AuthController auth;
    private final QuizAttemptRepository attempts;
    private final LoginRateLimiter perUser = new LoginRateLimiter(ANSWERS_PER_USER_PER_MINUTE, Duration.ofMinutes(1));
    private final LoginRateLimiter perIp = new LoginRateLimiter(ANSWERS_PER_IP_PER_MINUTE, Duration.ofMinutes(1));

    /** Wired up in App. attempts saves signed-in users' first answers for points and streaks. */
    public StudyController(StudyGenerator generator, StudyRepository repository, AuthController auth,
                           QuizAttemptRepository attempts) {
        this.generator = generator;
        this.repository = repository;
        this.auth = auth;
        this.attempts = attempts;
    }

    /** Adds the study routes. */
    public void register(RoutesConfig routes) {
        routes.get("/api/videos/{youtubeId}/study", this::handleGet);
        routes.post("/api/videos/{youtubeId}/study/answers", this::handleAnswer);
    }

    /** GET /api/videos/{youtubeId}/study: the summary and questions, or a status while it's written. */
    private void handleGet(Context ctx) {
        String youtubeId = youtubeId(ctx);
        StudyGenerator.Result result = generator.request(youtubeId, ctx.ip());
        if (result.status() == StudyGenerator.Status.NOT_FOUND) {
            throw ApiException.notFound(FeedController.VIDEO_NOT_FOUND);
        }
        ctx.json(body(result));
    }

    /**
     * The GET body. Questions leave out answerIndex and the explanation (SECURITY.md gap 15):
     * those only come back from the answers endpoint, after the answer is in.
     */
    static Map<String, Object> body(StudyGenerator.Result result) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", result.status().name().toLowerCase(Locale.ROOT));
        if (result.material() != null) {
            body.put("summary", result.material().summary());
            body.put("questions", result.material().questions().stream()
                    .map(q -> Map.of("type", q.type().value(), "question", q.question(), "options", q.options()))
                    .toList());
            // "transcript" or "description", so the page can say what the quiz is based on
            body.put("source", result.material().source().value());
        }
        return body;
    }

    /** POST /api/videos/{youtubeId}/study/answers: checks one answer and scores a signed-in first try. */
    private void handleAnswer(Context ctx) {
        Optional<User> user = auth.currentUser(ctx);
        limit(ctx, user);

        String youtubeId = youtubeId(ctx);
        AnswerRequest request = RequestBodies.parse(ctx, AnswerRequest.class);
        int questionIndex = NumberInput.index(request.question(), StudyMaterial.MAX_QUESTIONS, "Question");
        int choice = NumberInput.index(request.choice(), StudyMaterial.OPTIONS, "Choice");

        StudyMaterial.Question question = findQuestion(youtubeId, questionIndex, choice);
        boolean correct = choice == question.answerIndex();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("correct", correct);
        body.put("answerIndex", question.answerIndex());
        body.put("explanation", question.explanation());
        body.put("signedIn", user.isPresent());
        body.putAll(score(user, youtubeId, questionIndex, choice, correct));
        ctx.json(body);
    }

    /**
     * The saved question being answered. 404 without a quiz, 400 for a question or option it
     * doesn't have: a true/false question has only options 0 and 1, so 2 or 3 is refused there.
     */
    private StudyMaterial.Question findQuestion(String youtubeId, int questionIndex, int choice) {
        StudyMaterial material = repository.find(youtubeId)
                .orElseThrow(() -> ApiException.notFound(NO_QUIZ_YET));
        List<StudyMaterial.Question> questions = material.questions();
        if (questionIndex >= questions.size()) {
            throw ApiException.badRequest("That question doesn't exist.");
        }
        StudyMaterial.Question question = questions.get(questionIndex);
        if (choice >= question.options().size()) {
            throw ApiException.badRequest("That option doesn't exist.");
        }
        return question;
    }

    /**
     * Saves a signed-in user's answer and says what it earned. Guests' answers aren't saved, so
     * they never count. LinkedHashMap because streak is null for guests, which Map.of refuses.
     */
    private Map<String, Object> score(Optional<User> user, String youtubeId, int questionIndex, int choice,
                                      boolean correct) {
        Map<String, Object> score = new LinkedHashMap<>();
        if (user.isEmpty()) {
            score.put("counted", false);
            score.put("pointsEarned", 0);
            score.put("streak", null);
            return score;
        }
        QuizAttemptRepository.Recorded recorded = attempts
                .record(user.get().id(), youtubeId, questionIndex, choice, correct)
                .orElseThrow(() -> ApiException.notFound(NO_QUIZ_YET));
        score.put("counted", recorded.counted());
        score.put("pointsEarned", recorded.pointsEarned());
        score.put("streak", recorded.streak());
        return score;
    }

    // Counted before the input is checked, so a flood of bad requests is limited too. Each limit is
    // checked and counted in one step (checking first and counting after let a burst all get past
    // the check); an answer refused by the account limit gives the IP its count back.
    private void limit(Context ctx, Optional<User> user) {
        String ipKey = "ip:" + ClientIp.limitKey(ctx.ip());
        boolean allowed = perIp.tryRecord(ipKey);
        if (allowed && user.isPresent() && !perUser.tryRecord("user:" + user.get().id())) {
            perIp.undoLast(ipKey);
            allowed = false;
        }
        if (!allowed) {
            SecurityLog.failure("quiz_answer_rate_limited", ctx, user.map(User::id).orElse(null),
                    "too many quiz answers");
            throw ApiException.tooManyRequests(ANSWERING_TOO_FAST);
        }
    }

    /** The path's video id. Anything but 11 letters, digits, - or _ is a 400. */
    private static String youtubeId(Context ctx) {
        return FeedController.checkYoutubeId(ctx.pathParam("youtubeId"));
    }
}
