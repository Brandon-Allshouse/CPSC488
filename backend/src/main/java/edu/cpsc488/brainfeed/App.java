package edu.cpsc488.brainfeed;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.zaxxer.hikari.HikariDataSource;
import edu.cpsc488.brainfeed.admin.AdminController;
import edu.cpsc488.brainfeed.admin.AdminRepository;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.BreachedPasswordChecker;
import edu.cpsc488.brainfeed.auth.Mfa;
import edu.cpsc488.brainfeed.auth.MfaController;
import edu.cpsc488.brainfeed.auth.MfaRepository;
import edu.cpsc488.brainfeed.auth.PasswordHasher;
import edu.cpsc488.brainfeed.auth.PasswordPolicy;
import edu.cpsc488.brainfeed.auth.SecurityLog;
import edu.cpsc488.brainfeed.auth.SecurityLogFile;
import edu.cpsc488.brainfeed.auth.SessionRepository;
import edu.cpsc488.brainfeed.auth.UserRepository;
import edu.cpsc488.brainfeed.db.Database;
import edu.cpsc488.brainfeed.export.ExportController;
import edu.cpsc488.brainfeed.feed.FeedController;
import edu.cpsc488.brainfeed.feed.FeedRefresher;
import edu.cpsc488.brainfeed.feed.PlaylistController;
import edu.cpsc488.brainfeed.feed.PlaylistRepository;
import edu.cpsc488.brainfeed.feed.TopicRepository;
import edu.cpsc488.brainfeed.feed.VideoRepository;
import edu.cpsc488.brainfeed.feed.YouTubeClient;
import edu.cpsc488.brainfeed.flashcards.DeckController;
import edu.cpsc488.brainfeed.flashcards.DeckRepository;
import edu.cpsc488.brainfeed.flashcards.FlashcardAdminController;
import edu.cpsc488.brainfeed.flashcards.FlashcardController;
import edu.cpsc488.brainfeed.flashcards.FlashcardWriter;
import edu.cpsc488.brainfeed.flashcards.FlashcardRepository;
import edu.cpsc488.brainfeed.quickcheck.QuickCheckAdminController;
import edu.cpsc488.brainfeed.quickcheck.QuickCheckController;
import edu.cpsc488.brainfeed.quickcheck.QuickCheckRepository;
import edu.cpsc488.brainfeed.quickcheck.QuickCheckWriter;
import edu.cpsc488.brainfeed.reading.ReadingController;
import edu.cpsc488.brainfeed.reading.ReadingRefresher;
import edu.cpsc488.brainfeed.reading.ReadingRepository;
import edu.cpsc488.brainfeed.reading.ReadingSources;
import edu.cpsc488.brainfeed.saved.SavedVideoController;
import edu.cpsc488.brainfeed.saved.SavedVideoRepository;
import edu.cpsc488.brainfeed.saved.StudyNoteController;
import edu.cpsc488.brainfeed.saved.StudyNoteRepository;
import edu.cpsc488.brainfeed.learning.LearningProgressController;
import edu.cpsc488.brainfeed.learning.LearningProgressRepository;
import edu.cpsc488.brainfeed.learning.LearningProgressService;
import edu.cpsc488.brainfeed.history.WatchHistoryController;
import edu.cpsc488.brainfeed.history.WatchHistoryRepository;
import edu.cpsc488.brainfeed.llm.Llm;
import edu.cpsc488.brainfeed.goal.GoalController;
import edu.cpsc488.brainfeed.goal.GoalRepository;
import edu.cpsc488.brainfeed.mastery.MasteryController;
import edu.cpsc488.brainfeed.mastery.MasteryRepository;
import edu.cpsc488.brainfeed.llm.OllamaClient;
import edu.cpsc488.brainfeed.privacy.IpRetention;
import edu.cpsc488.brainfeed.progress.LeaderboardController;
import edu.cpsc488.brainfeed.progress.LeaderboardRepository;
import edu.cpsc488.brainfeed.progress.QuizAttemptRepository;
import edu.cpsc488.brainfeed.review.MissedQuestionController;
import edu.cpsc488.brainfeed.review.MissedQuestionRepository;
import edu.cpsc488.brainfeed.study.LatexCleanup;
import edu.cpsc488.brainfeed.study.QuizReportController;
import edu.cpsc488.brainfeed.study.QuizReportRepository;
import edu.cpsc488.brainfeed.study.StudyController;
import edu.cpsc488.brainfeed.study.StudyGenerator;
import edu.cpsc488.brainfeed.study.StudyRepository;
import edu.cpsc488.brainfeed.study.TranscriptFetcher;
import edu.cpsc488.brainfeed.topics.AiTopicRepository;
import edu.cpsc488.brainfeed.topics.TopicFinder;
import edu.cpsc488.brainfeed.topics.TopicFinderController;
import edu.cpsc488.brainfeed.topics.TopicReviewer;
import io.javalin.Javalin;
import io.javalin.config.JavalinConfig;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import io.javalin.http.HandlerType;
import io.javalin.json.JavalinJackson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.regex.Pattern;

/**
 * Backend entry point. Reads settings, connects to Postgres (applying any pending migrations),
 * wires up the controllers, and starts the Javalin HTTP server.
 *
 * <p>To add a feature, give its controller a {@code register(RoutesConfig routes)} method like
 * {@link AuthController}'s, and add it to the list in {@link #controllers}. Use
 * {@link AuthController#currentUser} to find out who is making a request.
 */
public class App {

    private static final Logger log = LoggerFactory.getLogger(App.class);

    /** What users see while the database can't be reached (503). */
    static final String DATABASE_DOWN = "We can't reach the database right now. Try again in a moment.";
    /** What users see for a bug (500). Never the details, which could help an attacker. */
    static final String INTERNAL_ERROR = "Something went wrong on our end.";

    // Defaults for settings left out of .env. Each setting is described in .env.example.
    static final int DEFAULT_PORT = 7070;
    private static final String DEFAULT_DB_URL = "jdbc:postgresql://localhost:5432/brainfeed";
    private static final String DEFAULT_DB_USER = "brainfeed";
    private static final String DEFAULT_ALLOWED_ORIGINS = "http://localhost:5173";
    private static final String DEFAULT_SECURITY_LOG_FILE = "logs/security.log";
    static final String DEFAULT_OLLAMA_MODEL = "gemma4:e4b";
    // DB_POOL_SIZE: Postgres allows 100 connections by default, so more could never all open.
    static final int MAX_POOL_SIZE = 100;
    // SECURITY_LOG_MAX_MB: the file is renamed to security.log.1 at this size, so about twice it is kept.
    static final int DEFAULT_SECURITY_LOG_MAX_MB = 5;
    static final int MAX_SECURITY_LOG_MAX_MB = 1_000;
    private static final long BYTES_PER_MB = 1_000_000;

    // Users must log in again after 7 days no matter what (NIST SP 800-63B allows up to 30),
    // or after 24 hours without using the site.
    static final Duration SESSION_LIFETIME = Duration.ofDays(7);
    static final Duration SESSION_IDLE_TIMEOUT = Duration.ofHours(24);
    // At most 4 passwords are hashed at once. Each hash needs ~19 MiB of RAM, so this caps
    // hashing memory at ~76 MiB even if someone floods the login endpoint.
    static final int MAX_CONCURRENT_HASHES = 4;

    // How often the background jobs run, each starting right away at startup.
    // Each feed run searches a few topics not refreshed in a week.
    private static final Duration FEED_REFRESH_EVERY = Duration.ofHours(1);
    private static final Duration READING_REFRESH_EVERY = Duration.ofMinutes(10);
    private static final Duration IP_RETENTION_EVERY = Duration.ofDays(1);

    // Largest request body the server will accept. Every current endpoint takes a few hundred
    // bytes, so 16 KB rejects oversized junk early. Raise it only if a new endpoint (e.g. file
    // upload) genuinely needs more.
    static final long MAX_REQUEST_BYTES = 16_384L;
    // HSTS for one year, subdomains included.
    private static final String HSTS = "max-age=31536000; includeSubDomains";

    private static final String HOW_TO_MAKE_A_SECRET =
            " See \"Create your .env file\" in the README for how to generate one.";

    private static final Set<HandlerType> STATE_CHANGING =
            Set.of(HandlerType.POST, HandlerType.PUT, HandlerType.PATCH, HandlerType.DELETE);

    // Ollama model names look like qwen3:4b or library/gemma4:e4b. It ends up in a URL body and the
    // database, so anything else in .env is a typo we stop on.
    private static final Pattern OLLAMA_MODEL = Pattern.compile("^[A-Za-z0-9._/-]{1,80}(:[A-Za-z0-9._-]{1,19})?$");

    /** The secrets that have no default. Read before anything else so a missing one stops startup first. */
    record Secrets(String dbPassword, byte[] pepper, byte[] mfaKey) {
    }

    /**
     * Starts the backend: reads settings (failing fast on missing secrets), migrates the database,
     * builds the repositories and controllers, starts the background workers and serves the API.
     */
    public static void main(String[] args) {
        Config settings = new Config(DotEnv.load());

        int port = settings.port("PORT", DEFAULT_PORT);
        // Secrets have no defaults on purpose: a missing secret stops startup with a clear error,
        // rather than letting the app quietly run with a password that's published on GitHub.
        Secrets secrets = new Secrets(settings.require("DB_PASSWORD"),
                decodePepper(settings.require("PASSWORD_PEPPER")),
                // Encrypts authenticator app secrets in the database (two-step verification).
                decodeMfaKey(settings.require("MFA_ENCRYPTION_KEY")));
        boolean secureCookies = Boolean.parseBoolean(settings.get("COOKIE_SECURE", "false"));
        Set<String> allowedOrigins = allowedOrigins(settings);
        // Our own reverse proxies, whose X-Forwarded-For header says who the real client is (see
        // ClientIp). Blank means nothing sits in front of the backend.
        ClientIp clientIp = new ClientIp(settings.get("TRUSTED_PROXIES", ""));

        SecurityLogFile securityLogFile = securityLogFile(settings);
        SecurityLog.writeTo(securityLogFile);
        HikariDataSource dataSource = connectOrExit(settings, secrets.dbPassword());

        // Every background executor, so the shutdown hook can stop them all.
        List<ExecutorService> workers = new ArrayList<>();
        List<Consumer<RoutesConfig>> controllers =
                controllers(settings, secrets, secureCookies, dataSource, securityLogFile, workers);

        Javalin app = Javalin.create(config -> {
            configure(config, secureCookies, allowedOrigins);
            // ctx.ip() everywhere (rate limits, security log, admin page) gives the real client.
            config.contextResolver.ip = ctx -> clientIp.resolveAll(ctx.req().getRemoteAddr(),
                    Collections.list(ctx.req().getHeaders("X-Forwarded-For")));

            config.routes.get("/api/health", ctx -> ctx.json(Map.of("status", "ok")));
            controllers.forEach(controller -> controller.accept(config.routes));
        });

        // On shutdown (docker compose stop, Ctrl+C): interrupt the background workers, stop taking
        // requests, then close the connection pool last since everything above uses it.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            workers.forEach(ExecutorService::shutdownNow);
            app.stop();
            dataSource.close();
        }));

        app.start(port);
    }

    /**
     * Where the frontend is served from, exactly as it appears in the browser's address bar
     * (scheme + host + port, no trailing slash), comma-separated. Used by rejectCrossSiteWrites.
     */
    static Set<String> allowedOrigins(Config settings) {
        return Arrays.stream(settings.get("ALLOWED_ORIGINS", DEFAULT_ALLOWED_ORIGINS).split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
    }

    /**
     * Security events also go to this file so admins can read them on the admin page. Once it
     * reaches SECURITY_LOG_MAX_MB it's renamed to security.log.1 and a new one is started.
     */
    static SecurityLogFile securityLogFile(Config settings) {
        int maxMb = settings.intInRange("SECURITY_LOG_MAX_MB", DEFAULT_SECURITY_LOG_MAX_MB, 1, MAX_SECURITY_LOG_MAX_MB);
        return new SecurityLogFile(Path.of(settings.get("SECURITY_LOG_FILE", DEFAULT_SECURITY_LOG_FILE)),
                maxMb * BYTES_PER_MB);
    }

    /**
     * Opens the connection pool and brings the schema up to date. If the database can't be reached
     * at all, stops the process with one plain line instead of a stack trace.
     */
    private static HikariDataSource connectOrExit(Config settings, String dbPassword) {
        String dbUrl = settings.get("DB_URL", DEFAULT_DB_URL);
        String dbUser = settings.get("DB_USER", DEFAULT_DB_USER);
        int poolSize = settings.intInRange("DB_POOL_SIZE", Database.DEFAULT_POOL_SIZE, 1, MAX_POOL_SIZE);
        try {
            HikariDataSource dataSource = Database.connect(dbUrl, dbUser, dbPassword, poolSize);
            Database.migrate(dataSource);
            return dataSource;
        } catch (RuntimeException e) {
            // A mistake in the schema file is a real error: let it stop startup with the full trace.
            if (!Database.isUnreachable(e)) {
                throw e;
            }
            // Without the database there's nothing to serve. Under docker compose the backend is
            // started again until the database is up (restart: unless-stopped). The URL has no
            // password in it.
            log.error("Can't reach the database at {} ({}). Is it running? Stopping; docker compose "
                    + "will try again.", dbUrl, e.getClass().getSimpleName());
            System.exit(1);
            throw e;
        }
    }

    /**
     * Builds every repository and controller and starts the background jobs. Returns each
     * controller's {@code register} method, in the order the routes are added.
     */
    private static List<Consumer<RoutesConfig>> controllers(Config settings, Secrets secrets, boolean secureCookies,
                                                            HikariDataSource dataSource,
                                                            SecurityLogFile securityLogFile,
                                                            List<ExecutorService> workers) {
        Mfa mfa = new Mfa(new MfaRepository(dataSource), secrets.mfaKey(), secrets.pepper());
        AuthController auth = authController(settings, secrets, secureCookies, dataSource, mfa);

        TopicRepository topics = new TopicRepository(dataSource);
        VideoRepository videos = new VideoRepository(dataSource);
        // Optional: without a key the app still runs, but no new videos are fetched.
        String youtubeKey = settings.get("YOUTUBE_API_KEY", null);
        FeedController.MissingVideoFetcher fetcher = startFeedRefresher(youtubeKey, topics, videos, workers);
        // One model client for summaries and topic reviews; null when OLLAMA_URL isn't set.
        Llm llm = llm(settings);
        // One worker thread for everything the model writes from a video or reading (summaries,
        // flashcards and Quick checks): Ollama answers one request at a time on a CPU, so they
        // just take turns.
        ExecutorService llmWriter = worker(workers, "study-writer");
        StudyGenerator.Descriptions descriptions = descriptions(youtubeKey);
        StudyGenerator.Transcripts transcripts = transcripts();
        StudyGenerator studyGenerator = studyGenerator(llm, transcripts, descriptions, dataSource, llmWriter);
        FlashcardRepository flashcardSets = new FlashcardRepository(dataSource);
        // Flashcard sets are written from Quick reads in the background, one at a time on the
        // summaries' worker, so the feed's Flashcards cards are ready when it loads.
        scheduledWorker(workers, "flashcard-scheduler").scheduleWithFixedDelay(
                new FlashcardWriter(flashcardSets, llm, llmWriter), FlashcardWriter.FIRST_RUN_AFTER.toSeconds(),
                FlashcardWriter.RUN_EVERY.toSeconds(), TimeUnit.SECONDS);
        QuickCheckRepository quickChecks = new QuickCheckRepository(dataSource);
        // Quick check questions are written the same way, on the same worker, in between the
        // flashcard runs (see QuickCheckWriter.FIRST_RUN_AFTER).
        scheduledWorker(workers, "quick-check-scheduler").scheduleWithFixedDelay(
                new QuickCheckWriter(quickChecks, llm, llmWriter), QuickCheckWriter.FIRST_RUN_AFTER.toSeconds(),
                QuickCheckWriter.RUN_EVERY.toSeconds(), TimeUnit.SECONDS);
        DeckRepository decks = new DeckRepository(dataSource);
        // Typed topics are added instantly; the model reviews each one afterwards on its own thread
        // (moves it, improves its search, removes harmful ones). See topics/TopicFinder.
        AiTopicRepository aiTopics = new AiTopicRepository(dataSource);
        TopicReviewer reviewer = new TopicReviewer(aiTopics, llm, worker(workers, "topic-reviewer"));
        reviewer.queueWaiting();
        AdminRepository adminRepository = new AdminRepository(dataSource);
        AdminController admin = new AdminController(adminRepository, auth, securityLogFile);
        ReadingRepository readingRepository = new ReadingRepository(dataSource);
        startReadingRefresher(settings, readingRepository, workers);
        startPrivacyJobs(dataSource, workers);
        MasteryRepository mastery = new MasteryRepository(dataSource);

        return List.of(
                auth::register,
                new MfaController(auth, mfa)::register,
                // Serving a feed page lines up summaries for its first videos (StudyGenerator.prefetch),
                // and a signed-in viewer's topic mastery brings a few videos forward.
                new FeedController(topics, videos, auth, fetcher, studyGenerator::prefetch, mastery::feedBoosts)::register,
                new SavedVideoController(new SavedVideoRepository(dataSource), auth)::register,
                new StudyNoteController(new StudyNoteRepository(dataSource), auth)::register,
                new LearningProgressController(
                        new LearningProgressService(new LearningProgressRepository(dataSource)), auth)::register,
                admin::register,
                new ExportController(adminRepository, admin)::register,
                new WatchHistoryController(
                        new WatchHistoryRepository(dataSource, WatchHistoryController.LIMIT), auth)::register,
                new PlaylistController(new PlaylistRepository(dataSource), auth)::register,
                // The repository is a thin wrapper over the pool, so the answer checks get their own copy.
                new StudyController(studyGenerator, new StudyRepository(dataSource), auth,
                        new QuizAttemptRepository(dataSource))::register,
                // Signed-in users can flag a wrong summary or quiz; admins act on it from the admin page.
                new QuizReportController(new QuizReportRepository(dataSource), auth)::register,
                new LeaderboardController(new LeaderboardRepository(dataSource), auth)::register,
                // Retrying missed questions never writes to quiz_attempts, so it can't change scores.
                new MissedQuestionController(new MissedQuestionRepository(dataSource), auth)::register,
                // Topic levels and checkpoints. Checkpoint answers don't score either.
                new MasteryController(mastery, auth)::register,
                // The daily goal counts learning actions already stored by the routes above.
                new GoalController(new GoalRepository(dataSource), auth)::register,
                new TopicFinderController(new TopicFinder(aiTopics), reviewer, fetcher, auth)::register,
                new ReadingController(readingRepository)::register,
                // Flashcards from Quick reads for the feed, shared by everyone; saving them to a
                // deck and reviewing need a login. Admins can have a bad set written again.
                new FlashcardController(flashcardSets, decks, auth)::register,
                new DeckController(decks, auth)::register,
                new FlashcardAdminController(flashcardSets, admin)::register,
                // Quick check questions from Quick reads: practice only, answers checked on the
                // server. Admins can have a bad set written again.
                new QuickCheckController(quickChecks, auth)::register,
                new QuickCheckAdminController(quickChecks, admin)::register);
    }

    /** Sign-up, login, sessions and the password rules. */
    private static AuthController authController(Config settings, Secrets secrets, boolean secureCookies,
                                                 HikariDataSource dataSource, Mfa mfa) {
        boolean breachCheck = Boolean.parseBoolean(settings.get("PASSWORD_BREACH_CHECK", "true"));
        SessionRepository sessions = new SessionRepository(dataSource, SESSION_LIFETIME, SESSION_IDLE_TIMEOUT);
        PasswordHasher hasher = new PasswordHasher(secrets.pepper(), MAX_CONCURRENT_HASHES);
        // Turning the breach check off (PASSWORD_BREACH_CHECK=false) is for working offline only.
        PasswordPolicy policy = new PasswordPolicy(breachCheck ? new BreachedPasswordChecker() : password -> false);
        return new AuthController(new UserRepository(dataSource), sessions, hasher, policy, mfa, secureCookies);
    }

    /**
     * Fetches videos from YouTube: right away, then every {@link #FEED_REFRESH_EVERY}. New picks are
     * fetched on demand on the same thread (see FeedRefresher). Without a key nothing is fetched.
     */
    private static FeedController.MissingVideoFetcher startFeedRefresher(String youtubeKey, TopicRepository topics,
                                                                         VideoRepository videos,
                                                                         List<ExecutorService> workers) {
        if (youtubeKey == null) {
            log.warn("YOUTUBE_API_KEY is not set, so no videos will be fetched. See .env.example.");
            return topicIds -> false;
        }
        ScheduledExecutorService scheduler = scheduledWorker(workers, "feed-refresher");
        FeedRefresher refresher = new FeedRefresher(topics, videos, new YouTubeClient(youtubeKey), scheduler);
        scheduleFromNow(scheduler, refresher, FEED_REFRESH_EVERY);
        return refresher;
    }

    /**
     * Quick reads: openings from Wikipedia, Wikibooks and Wikiversity and arXiv and OpenAlex
     * abstracts for each topic, looked up slowly in the background on a thread of their own (each request waits
     * seconds after the last, which mustn't hold up YouTube fetches). WIKIPEDIA_READINGS=false
     * turns all lookups off, e.g. to work offline; READING_SOURCES picks which sources are used.
     * Already stored readings are still shown either way.
     */
    private static void startReadingRefresher(Config settings, ReadingRepository readings,
                                              List<ExecutorService> workers) {
        if (!Boolean.parseBoolean(settings.get("WIKIPEDIA_READINGS", "true"))) {
            return;
        }
        ReadingRefresher refresher = new ReadingRefresher(readings, ReadingSources.build(
                settings.get("READING_SOURCES", null), settings.get("WIKIPEDIA_CONTACT", null),
                settings.get("OPENALEX_API_KEY", null)));
        scheduleFromNow(scheduledWorker(workers, "reading-refresher"), refresher, READING_REFRESH_EVERY);
    }

    /**
     * Stored IP addresses are cleared after 90 days (IpRetention.KEEP): once at startup, which
     * catches up on days the app was off, then daily. It's a few quick UPDATEs, but it gets a
     * thread of its own so a slow Wikipedia or YouTube run can't hold it up. Quizzes saved with
     * LaTeX before the parser refused it are removed once at startup on the same thread, so
     * they're written again when opened; it's one quick pass over video_study.
     */
    private static void startPrivacyJobs(HikariDataSource dataSource, List<ExecutorService> workers) {
        ScheduledExecutorService retentionWorker = scheduledWorker(workers, "ip-retention");
        scheduleFromNow(retentionWorker, new IpRetention(dataSource), IP_RETENTION_EVERY);
        retentionWorker.execute(new LatexCleanup(new StudyRepository(dataSource)));
    }

    /** Runs {@code job} now and then again {@code every} after each run ends. */
    private static void scheduleFromNow(ScheduledExecutorService worker, Runnable job, Duration every) {
        worker.scheduleWithFixedDelay(job, 0, every.toSeconds(), TimeUnit.SECONDS);
    }

    /** A one-thread background worker, added to {@code workers} so shutdown stops it. */
    private static ExecutorService worker(List<ExecutorService> workers, String name) {
        ExecutorService worker = Executors.newSingleThreadExecutor(daemonThread(name));
        workers.add(worker);
        return worker;
    }

    /** Same, for a worker that runs jobs on a timer. */
    private static ScheduledExecutorService scheduledWorker(List<ExecutorService> workers, String name) {
        ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(daemonThread(name));
        workers.add(worker);
        return worker;
    }

    /**
     * Named daemon threads, so they show up by name in thread dumps and never keep the JVM alive
     * on their own after the server stops.
     */
    static ThreadFactory daemonThread(String name) {
        return task -> {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    /**
     * The free model running in Ollama, used for video summaries and reviewing new topics. Without
     * OLLAMA_URL the app still runs: saved summaries are shown, but nothing new is written.
     */
    static Llm llm(Config settings) {
        String ollamaUrl = settings.get("OLLAMA_URL", null);
        String model = settings.get("OLLAMA_MODEL", DEFAULT_OLLAMA_MODEL);
        if (!OLLAMA_MODEL.matcher(model).matches()) {
            throw new IllegalStateException("OLLAMA_MODEL must be an Ollama model name like " + DEFAULT_OLLAMA_MODEL + ".");
        }
        if (ollamaUrl == null) {
            log.warn("OLLAMA_URL is not set, so video summaries and AI reviews of new topics are off. See .env.example.");
            return null;
        }
        if (!ollamaUrl.startsWith("http://") && !ollamaUrl.startsWith("https://")) {
            throw new IllegalStateException("OLLAMA_URL must start with http:// or https://.");
        }
        log.info("Video summaries and topic reviews use {} at {}", model, ollamaUrl);
        return new OllamaClient(ollamaUrl, model);
    }

    /** Video descriptions from YouTube, for summaries of videos without captions. Empty without a key. */
    private static StudyGenerator.Descriptions descriptions(String youtubeKey) {
        if (youtubeKey == null) {
            return youtubeId -> Optional.empty();
        }
        YouTubeClient youtube = new YouTubeClient(youtubeKey);
        return youtubeId -> {
            try {
                return youtube.description(youtubeId);
            } catch (IOException e) {
                // the summary can still be written from the title
                log.warn("Couldn't get the description for video {}: {}", youtubeId, e.getMessage());
                return Optional.empty();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Optional.empty();
            }
        };
    }

    /** Video captions with yt-dlp, which is only in the Docker image. Without it, descriptions are used as before. */
    private static StudyGenerator.Transcripts transcripts() {
        Optional<TranscriptFetcher> fetcher = TranscriptFetcher.installed();
        if (fetcher.isPresent()) {
            log.info("Summaries read video transcripts when there are English captions");
            return fetcher.get();
        }
        log.info("Summaries use descriptions only: yt-dlp isn't installed");
        return StudyGenerator.NO_TRANSCRIPTS;
    }

    /**
     * Writes video summaries and quizzes in the background (see StudyGenerator), on {@code worker}:
     * its own thread, since the model takes much longer than a YouTube search and shouldn't hold up
     * new topics' videos.
     */
    private static StudyGenerator studyGenerator(Llm llm, StudyGenerator.Transcripts transcripts,
                                                 StudyGenerator.Descriptions descriptions,
                                                 HikariDataSource dataSource, ExecutorService worker) {
        StudyGenerator generator = new StudyGenerator(new StudyRepository(dataSource), llm, transcripts, descriptions,
                worker);
        // Loads the model in the background so the first summary doesn't wait ~10 seconds for it.
        // If Ollama isn't up yet this only logs a warning.
        generator.warmUp();
        return generator;
    }

    /**
     * Strict JSON: bodies with fields we don't expect are rejected instead of silently ignored, and
     * so are bodies naming a field twice, like {"choice":0,"choice":3}, where which one counts
     * would depend on the parser (OWASP ASVS 5.1.1, parameter pollution), and bodies with anything
     * after the JSON value, like {"choice":0}{"choice":3}, which would otherwise be half read.
     * Whole-number fields refuse decimals like 1.5 (Jackson would quietly round them down) and
     * null, so a number field only ever holds the number that was sent. Text fields refuse numbers
     * and true/false, which Jackson would otherwise turn into "5" or "true".
     */
    static ObjectMapper jsonMapper() {
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);
        mapper.coercionConfigFor(LogicalType.Textual)
                .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
        return mapper;
    }

    /**
     * The settings and protections every route gets: JSON handling, the body size cap, security
     * headers, the CSRF check and safe error responses. The API tests use this same method, so
     * they test exactly what runs in production.
     */
    public static void configure(JavalinConfig config, boolean https, Set<String> allowedOrigins) {
        config.jsonMapper(new JavalinJackson(jsonMapper(), false));
        config.http.maxRequestSize = MAX_REQUEST_BYTES;
        config.startup.showJavalinBanner = false;
        // Don't advertise the server software and version to attackers.
        config.jetty.modifyHttpConfiguration(http -> http.setSendServerVersion(false));

        // Runs before every route, so new endpoints get these protections automatically.
        config.routes.before(ctx -> {
            setSecurityHeaders(ctx, https);
            rejectCrossSiteWrites(ctx, allowedOrigins);
        });

        // Expected errors (bad input, not logged in, ...) become {"error": "..."} with their status.
        config.routes.exception(ApiException.class, (e, ctx) ->
                ctx.status(e.status()).json(Map.of("error", e.getMessage())));
        // Anything else is a bug, or the database being down. Log the details here, but only send
        // the client a generic message, since stack traces and SQL errors reveal internals an
        // attacker could use. A database outage is a 503 with its own message, so the page can say
        // "try again" rather than suggest something is broken; the pool reconnects on its own once
        // the database is back, so nothing needs restarting.
        config.routes.exception(Exception.class, (e, ctx) -> {
            if (Database.isUnreachable(e)) {
                log.warn("Database unreachable on {} {}: {}", ctx.method(), ctx.path(), e.toString());
                ctx.status(503).json(Map.of("error", DATABASE_DOWN));
                return;
            }
            log.error("Unhandled error on {} {}", ctx.method(), ctx.path(), e);
            ctx.status(500).json(Map.of("error", INTERNAL_ERROR));
        });
    }

    /** Adds the security headers every API response gets. {@code https} turns on HSTS. */
    private static void setSecurityHeaders(Context ctx, boolean https) {
        // The API only returns JSON. Even if someone tricks a browser into opening an API URL
        // directly, these make sure the response can't run scripts, be framed by another site
        // (clickjacking), be reinterpreted as HTML, or be cached with user data in it.
        ctx.header("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'");
        ctx.header("X-Content-Type-Options", "nosniff");
        ctx.header("X-Frame-Options", "DENY");
        ctx.header("Referrer-Policy", "no-referrer");
        ctx.header("Cache-Control", "no-store");
        // Other sites can't even load an API response as an image or script (Spectre-style leaks).
        ctx.header("Cross-Origin-Resource-Policy", "same-origin");
        // HSTS tells browsers to only ever use HTTPS for this site. Sending it over plain HTTP
        // (local dev) would be ignored at best, so only send it when we're behind HTTPS.
        if (https) {
            ctx.header("Strict-Transport-Security", HSTS);
        }
    }

    /**
     * Blocks cross-site request forgery (CSRF): another website making a logged-in user's browser
     * send requests to our API. This is a second layer on top of the SameSite=Strict cookie.
     *
     * <ul>
     *   <li>Requiring {@code Content-Type: application/json}: a plain HTML form on another site
     *       can't set that header, and a script on another site that sets it triggers a CORS
     *       "preflight" check, which this server never approves.</li>
     *   <li>Checking {@code Origin}: browsers attach it to cross-site POSTs, so we reject any that
     *       don't come from our frontend. Requests with no Origin (curl, Postman, tests) are
     *       allowed, because they don't carry a victim's browser cookies.</li>
     * </ul>
     *
     * The frontend's {@code request()} helper in {@code api/client.ts} sets the header automatically.
     */
    private static void rejectCrossSiteWrites(Context ctx, Set<String> allowedOrigins) {
        if (!STATE_CHANGING.contains(ctx.method())) {
            return;
        }
        String contentType = ctx.header("Content-Type");
        if (contentType == null || !contentType.toLowerCase().startsWith("application/json")) {
            throw ApiException.unsupportedMediaType("Requests must be sent as JSON.");
        }
        String origin = ctx.header("Origin");
        if (origin != null && !allowedOrigins.contains(origin)) {
            // Logged with the origin, which is either an attack or a misconfigured ALLOWED_ORIGINS
            // (e.g. opening the site as 127.0.0.1 instead of localhost). SecurityLog cleans the value.
            SecurityLog.failure("cross_site_write", ctx, null, "origin " + origin + " not in ALLOWED_ORIGINS");
            throw ApiException.forbidden("Cross-site request blocked.");
        }
    }

    /** Decodes the base64 pepper from .env and checks it's long enough (256 bits). */
    static byte[] decodePepper(String value) {
        byte[] bytes = decodeBase64("PASSWORD_PEPPER", value);
        if (bytes.length < PasswordHasher.MIN_PEPPER_BYTES) {
            throw new IllegalStateException("PASSWORD_PEPPER must be at least " + PasswordHasher.MIN_PEPPER_BYTES
                    + " bytes." + HOW_TO_MAKE_A_SECRET);
        }
        return bytes;
    }

    /**
     * Decodes MFA_ENCRYPTION_KEY. Exactly 32 bytes, since it's an AES-256 key: anything else is a
     * copy-paste mistake, and a shorter key would quietly mean weaker encryption.
     */
    static byte[] decodeMfaKey(String value) {
        byte[] bytes = decodeBase64("MFA_ENCRYPTION_KEY", value);
        if (bytes.length != Mfa.KEY_BYTES) {
            throw new IllegalStateException("MFA_ENCRYPTION_KEY must be exactly " + Mfa.KEY_BYTES
                    + " bytes." + HOW_TO_MAKE_A_SECRET);
        }
        return bytes;
    }

    /** A base64 secret from .env, with a startup error naming the setting if it isn't base64. */
    private static byte[] decodeBase64(String name, String value) {
        try {
            return Base64.getDecoder().decode(value.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(name + " must be base64." + HOW_TO_MAKE_A_SECRET);
        }
    }

    /**
     * Looks up a setting: a real environment variable wins, otherwise the value from .env
     * (see {@link DotEnv}), otherwise the fallback. Blank values count as unset. The environment is
     * passed in so tests can check the order without changing the real one.
     */
    record Config(Map<String, String> dotEnv, UnaryOperator<String> environment) {

        // Highest TCP port number.
        private static final int MAX_PORT = 65_535;

        /** Reads the real environment; the two-argument form lets tests pass in a fake one. */
        Config(Map<String, String> dotEnv) {
            this(dotEnv, System::getenv);
        }

        /** The setting's value, or {@code fallback} when it's unset or blank in both places. */
        String get(String name, String fallback) {
            String value = environment.apply(name);
            if (value == null || value.isBlank()) {
                value = dotEnv.get(name);
            }
            return value == null || value.isBlank() ? fallback : value;
        }

        /** A TCP port number, with a clear startup error instead of a bare NumberFormatException. */
        int port(String name, int fallback) {
            return intInRange(name, fallback, 1, MAX_PORT, "a port number");
        }

        /**
         * A whole number from {@code min} to {@code max}, or {@code fallback} when unset. Letters,
         * decimals and out-of-range values stop startup with a message naming the setting and the
         * value, instead of a bare NumberFormatException.
         */
        int intInRange(String name, int fallback, int min, int max) {
            return intInRange(name, fallback, min, max, "a whole number");
        }

        private int intInRange(String name, int fallback, int min, int max, String what) {
            String value = get(name, null);
            if (value == null) {
                return fallback;
            }
            try {
                int number = Integer.parseInt(value.trim());
                if (number >= min && number <= max) {
                    return number;
                }
            } catch (NumberFormatException ignored) {
                // falls through to the clearer message below
            }
            throw new IllegalStateException(name + " must be " + what + " from " + min + " to " + max
                    + ", but .env has \"" + value + "\".");
        }

        /** A setting with no safe default (secrets): stops startup with a how-to message if it's missing. */
        String require(String name) {
            String value = get(name, null);
            if (value == null) {
                throw new IllegalStateException(name + " is not set. Copy .env.example to .env in the repo root"
                        + " and fill it in (see \"Create your .env file\" in the README).");
            }
            return value;
        }
    }
}
