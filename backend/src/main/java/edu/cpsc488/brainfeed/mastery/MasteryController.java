package edu.cpsc488.brainfeed.mastery;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.RequestBodies;
import edu.cpsc488.brainfeed.RequestLimit;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.SecurityLog;
import edu.cpsc488.brainfeed.auth.User;
import edu.cpsc488.brainfeed.feed.FeedController;
import edu.cpsc488.brainfeed.feed.NumberInput;
import edu.cpsc488.brainfeed.study.StudyController;
import edu.cpsc488.brainfeed.study.StudyMaterial;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Topic mastery: earned levels per topic and the checkpoints between them ("Topic mastery API" in
 * docs/api.md; the rules are in {@link MasteryRules}).
 * <ul>
 *   <li>GET /api/me/mastery: every topic with a level, grouped by subject, and the open checkpoint.</li>
 *   <li>POST /api/me/mastery/topics/{topicId}/checkpoint: starts the next checkpoint, or gives back
 *       the open one for that topic.</li>
 *   <li>POST /api/me/mastery/topics/{topicId}/placement: starts a placement in a followed topic at
 *       level 0 or 1, or gives back the open one for that topic.</li>
 *   <li>POST /api/me/mastery/checkpoints/{checkpointId}/answers: checks one answer on the server.</li>
 * </ul>
 * All need a login. The user always comes from the session and the time from the server's clock.
 * Checkpoint answers never earn points or change quiz_attempts.
 */
public class MasteryController {

    // Starting or resuming is one click per checkpoint, so 30 a minute is far past real use.
    static final int STARTS_PER_USER_PER_MINUTE = 30;
    static final int STARTS_PER_IP_PER_MINUTE = 120;
    // The same budget as quiz answers (StudyController), counted separately.
    static final int ANSWERS_PER_USER_PER_MINUTE = 30;
    static final int ANSWERS_PER_IP_PER_MINUTE = 120;

    static final String NO_LEVEL = "You don't have a level in that topic yet. Answer a question right in one of its videos first.";
    // Also what a topic id that doesn't exist (or that this user can't see) gets, so ids can't be probed.
    static final String NOT_FOLLOWED = "You can only take a placement in a topic you follow. Add it on the Interests page first.";
    // One message for someone else's checkpoint, a made-up id and one that's over, so ids can't be probed.
    static final String NOT_OPEN = "That checkpoint isn't open any more. Start it again from Mastery.";
    static final String ALREADY_ANSWERED = "You already answered that question.";
    static final String DAILY_LIMIT = "You've started " + MasteryRules.STARTS_PER_DAY
            + " checkpoints in the last day. Try again tomorrow.";

    static final String NO_SUCH_OPTION = "That option doesn't exist.";

    /**
     * The answer body: {"question": 0-4, "choice": 0-3, or 0-1 on a true/false question}. JsonNode,
     * so "1", 1.5 and null are refused.
     */
    record AnswerRequest(JsonNode question, JsonNode choice) {
    }

    private final MasteryRepository repository;
    private final Function<Context, Optional<User>> currentUser;
    private final Clock clock;
    // The Mastery tab and the feed each read this once per visit; this only stops a flood.
    private final RequestLimit readLimit = RequestLimit.perIp("mastery_reads_rate_limited",
            FeedController.READS_PER_IP_PER_MINUTE, FeedController.SLOW_DOWN);
    private final RequestLimit startLimit = RequestLimit.perIpAndUser("mastery_checkpoint_starts_rate_limited",
            STARTS_PER_IP_PER_MINUTE, STARTS_PER_USER_PER_MINUTE, FeedController.SLOW_DOWN_CHANGES);
    private final RequestLimit answerLimit = RequestLimit.perIpAndUser("mastery_answers_rate_limited",
            ANSWERS_PER_IP_PER_MINUTE, ANSWERS_PER_USER_PER_MINUTE, StudyController.ANSWERING_TOO_FAST);

    /** Wired up in App; the user comes from the session cookie. */
    public MasteryController(MasteryRepository repository, AuthController auth) {
        this(repository, auth::currentUser, Clock.systemUTC());
    }

    /** Lets tests stand in for the session lookup and the clock. */
    MasteryController(MasteryRepository repository, Function<Context, Optional<User>> currentUser, Clock clock) {
        this.repository = repository;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    /** Adds the mastery routes. */
    public void register(RoutesConfig routes) {
        routes.get("/api/me/mastery", this::handleOverview);
        routes.post("/api/me/mastery/topics/{topicId}/checkpoint", this::handleStart);
        routes.post("/api/me/mastery/topics/{topicId}/placement", this::handlePlacement);
        routes.post("/api/me/mastery/checkpoints/{checkpointId}/answers", this::handleAnswer);
    }

    /** The logged-in user, or a 401. */
    private User requireUser(Context ctx) {
        return currentUser.apply(ctx).orElseThrow(ApiException::notLoggedIn);
    }

    /** Checks a limit per IP, then the session, then per account. */
    private User requireUser(Context ctx, RequestLimit limit) {
        String ipKey = limit.checkIp(ctx);
        User user = requireUser(ctx);
        limit.checkUser(ctx, ipKey, user.id());
        return user;
    }

    /** GET /api/me/mastery: levels grouped by subject, with totals and the open checkpoint. */
    private void handleOverview(Context ctx) {
        readLimit.checkIp(ctx);
        User user = requireUser(ctx);
        ctx.json(overview(repository.overview(user.id(), clock.instant())));
    }

    /** POST /api/me/mastery/topics/{topicId}/checkpoint: starts or resumes the topic's checkpoint. */
    private void handleStart(Context ctx) {
        User user = requireUser(ctx, startLimit);
        int topicId = parseId(ctx.pathParam("topicId"), Integer.MAX_VALUE, "Invalid topic id.").intValue();
        respond(ctx, user, repository.start(user.id(), topicId, clock.instant()), NO_LEVEL);
    }

    /**
     * POST /api/me/mastery/topics/{topicId}/placement: starts or resumes the topic's placement. It
     * shares the start limits, the daily count and the one-open rule with checkpoints.
     */
    private void handlePlacement(Context ctx) {
        User user = requireUser(ctx, startLimit);
        int topicId = parseId(ctx.pathParam("topicId"), Integer.MAX_VALUE, "Invalid topic id.").intValue();
        respond(ctx, user, repository.startPlacement(user.id(), topicId, clock.instant()), NOT_FOLLOWED);
    }

    /** The start's body, or the error for why it was refused. */
    private static void respond(Context ctx, User user, MasteryRepository.Start start, String notFound) {
        if (start.refusal() != null) {
            switch (start.refusal()) {
                case NOT_FOUND -> throw ApiException.notFound(notFound);
                case NOT_NOW -> throw ApiException.conflict(start.message());
                case DAILY_LIMIT -> {
                    SecurityLog.failure("mastery_checkpoint_daily_limit", ctx, user.id(), "daily checkpoint limit");
                    throw ApiException.tooManyRequests(DAILY_LIMIT);
                }
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("resumed", start.resumed());
        body.put("checkpoint", checkpoint(start.checkpoint()));
        ctx.json(body);
    }

    /** POST /api/me/mastery/checkpoints/{checkpointId}/answers: checks one answer. */
    private void handleAnswer(Context ctx) {
        User user = requireUser(ctx, answerLimit);
        long checkpointId = parseId(ctx.pathParam("checkpointId"), Long.MAX_VALUE, "Invalid checkpoint id.");
        AnswerRequest request = RequestBodies.parse(ctx, AnswerRequest.class);
        int position = NumberInput.index(request.question(), MasteryRules.CHECKPOINT_QUESTIONS, "Question");
        int choice = NumberInput.index(request.choice(), StudyMaterial.OPTIONS, "Choice");

        MasteryRepository.Answered answered = repository.answer(user.id(), checkpointId, position, choice, clock.instant());
        if (answered.refusal() == MasteryRepository.AnswerRefusal.NOT_OPEN) {
            throw ApiException.notFound(NOT_OPEN);
        }
        if (answered.refusal() == MasteryRepository.AnswerRefusal.ALREADY_ANSWERED) {
            throw ApiException.conflict(ALREADY_ANSWERED);
        }
        if (answered.refusal() == MasteryRepository.AnswerRefusal.NO_SUCH_OPTION) {
            throw ApiException.badRequest(NO_SUCH_OPTION);
        }
        ctx.json(answer(answered));
    }

    /**
     * The overview body. Subjects are in name order; topics stay in id order (seeded ones are in
     * learning order). A subject's own entry is there when videos sit directly in the subject.
     */
    static Map<String, Object> overview(MasteryRepository.Overview overview) {
        Map<Integer, List<TopicProgress>> bySubject = new LinkedHashMap<>();
        for (TopicProgress topic : overview.topics()) {
            bySubject.computeIfAbsent(topic.subjectId(), id -> new ArrayList<>()).add(topic);
        }
        List<Map<String, Object>> subjects = new ArrayList<>();
        for (List<TopicProgress> group : bySubject.values()) {
            TopicProgress first = group.get(0);
            Map<String, Object> subject = new LinkedHashMap<>();
            subject.put("subjectId", first.subjectId());
            subject.put("subject", first.subject());
            List<TopicProgress> sub = group.stream().filter(t -> t.topicId() != t.subjectId()).toList();
            subject.put("own", group.stream().filter(t -> t.topicId() == t.subjectId()).findFirst()
                    .map(MasteryController::topic).orElse(null));
            subject.put("topics", sub.stream().map(MasteryController::topic).toList());
            subject.put("topicsAtLevelTwo", sub.stream().filter(t -> t.level() >= 2).count());
            subjects.add(subject);
        }
        subjects.sort(Comparator.comparing(s -> ((String) s.get("subject")).toLowerCase(Locale.ROOT)));

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("topics", overview.topics().size());
        summary.put("atLevelTwo", overview.topics().stream().filter(t -> t.level() >= 2).count());
        summary.put("ready", overview.topics().stream().filter(TopicProgress::ready).count());
        summary.put("needsPractice", overview.topics().stream().filter(TopicProgress::needsPractice).count());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("maxLevel", MasteryRules.MAX_LEVEL);
        body.put("summary", summary);
        MasteryRepository.OpenCheckpoint open = overview.open();
        if (open == null) {
            body.put("openCheckpoint", null);
        } else {
            Map<String, Object> openBody = new LinkedHashMap<>();
            openBody.put("id", open.id());
            openBody.put("topicId", open.topicId());
            openBody.put("topic", open.topic());
            openBody.put("kind", open.kind());
            openBody.put("toLevel", toLevel(open.kind(), open.fromLevel()));
            openBody.put("expiresAt", open.expiresAt());
            body.put("openCheckpoint", openBody);
        }
        body.put("subjects", subjects);
        body.put("placements", overview.placements().stream().map(MasteryController::placement).toList());
        return body;
    }

    /** One placement on offer. */
    static Map<String, Object> placement(Placement p) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("topicId", p.topicId());
        body.put("topic", p.topic());
        body.put("subject", p.subject());
        body.put("parent", p.parent());
        body.put("level", p.level());
        body.put("toLevel", MasteryRules.PLACEMENT_LEVEL);
        body.put("status", p.status());
        body.put("hint", p.hint());
        body.put("retryAt", p.retryAt());
        body.put("videos", p.videos());
        body.put("videosNeeded", p.videosNeeded());
        return body;
    }

    /** Where a pass leads: the next level, or level 2 for a placement. */
    static int toLevel(String kind, int fromLevel) {
        return MasteryRepository.PLACEMENT.equals(kind) ? MasteryRules.PLACEMENT_LEVEL : fromLevel + 1;
    }

    /** One topic in the overview. */
    static Map<String, Object> topic(TopicProgress t) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("topicId", t.topicId());
        body.put("topic", t.topic());
        body.put("parent", t.parent());
        body.put("level", t.level());
        body.put("nextLevel", t.nextLevel());
        body.put("rightAnswers", t.rightAnswers());
        body.put("rightNeeded", t.rightNeeded());
        body.put("videos", t.videos());
        body.put("videosNeeded", t.videosNeeded());
        body.put("status", t.status());
        body.put("hint", t.hint());
        body.put("retryAt", t.retryAt());
        body.put("needsPractice", t.needsPractice());
        body.put("lastPracticed", t.lastPracticed());
        return body;
    }

    /** A checkpoint for the page: questions without the answers, except ones already answered. */
    static Map<String, Object> checkpoint(MasteryRepository.Checkpoint checkpoint) {
        List<Map<String, Object>> questions = new ArrayList<>();
        for (MasteryRepository.Question q : checkpoint.questions()) {
            Map<String, Object> question = new LinkedHashMap<>();
            question.put("position", q.position());
            question.put("youtubeId", q.youtubeId());
            question.put("videoTitle", q.videoTitle());
            question.put("type", q.type().value());
            question.put("question", q.question());
            question.put("options", q.options());
            question.put("answer", q.answer() == null ? null : answerBody(q.answer()));
            questions.add(question);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", checkpoint.id());
        body.put("topicId", checkpoint.topicId());
        body.put("topic", checkpoint.topic());
        body.put("kind", checkpoint.kind());
        body.put("fromLevel", checkpoint.fromLevel());
        body.put("toLevel", toLevel(checkpoint.kind(), checkpoint.fromLevel()));
        body.put("expiresAt", checkpoint.expiresAt());
        body.put("passMark", MasteryRules.CHECKPOINT_QUESTIONS - MasteryRules.MAX_WRONG_TO_PASS);
        body.put("questions", questions);
        return body;
    }

    private static Map<String, Object> answerBody(MasteryRepository.Answer answer) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("choice", answer.choice());
        body.put("correct", answer.correct());
        body.put("answerIndex", answer.answerIndex());
        body.put("explanation", answer.explanation());
        return body;
    }

    /** The answer body. correct, answerIndex and explanation are null for a dropped question. */
    static Map<String, Object> answer(MasteryRepository.Answered answered) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("dropped", answered.dropped());
        MasteryRepository.Answer answer = answered.answer();
        body.put("correct", answer == null ? null : answer.correct());
        body.put("answerIndex", answer == null ? null : answer.answerIndex());
        body.put("explanation", answer == null ? null : answer.explanation());
        body.put("total", answered.progress().total());
        body.put("answered", answered.progress().answered());
        body.put("right", answered.progress().right());
        body.put("finished", answered.outcome() != null);
        body.put("result", answered.outcome() == null ? null : answered.outcome().value());
        body.put("level", answered.level());
        return body;
    }

    /** An id from the URL: plain digits from 1 to {@code max}, or a 400. */
    static Long parseId(String text, long max, String message) {
        Long id = NumberInput.parse(text);
        if (id == null || id < 1 || id > max || !text.equals(text.strip())) {
            throw ApiException.badRequest(message);
        }
        return id;
    }
}
