package edu.cpsc488.brainfeed.topics;

import edu.cpsc488.brainfeed.llm.Llm;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Looks at each typed topic after it's been added, on a background thread, so adding stays
 * instant even though the model takes 10-30 seconds. Until it has passed the review, a typed topic
 * is only seen by the people who follow it (the topics.listed column, SECURITY.md gap 17). The model:
 * <ul>
 *   <li>flags harmful topics: those are removed and their names blocked, like an admin removal,
 *       and logged in admin_actions and the security log</li>
 *   <li>picks a better place than {@link SubjectGuesser}'s quick guess, moving the topic under a
 *       subject or one of its seeded sub-subjects</li>
 *   <li>writes a better YouTube search than "name explained"</li>
 * </ul>
 * If the model's replies can't be used, the topic is held for an admin instead of being let
 * through: it stays private until an admin approves or removes it.
 *
 * <p>Topics wait in the database (reviewed_at is NULL), so a restart doesn't skip any:
 * {@link #queueWaiting()} runs at startup. Without Ollama nothing is reviewed, so typed topics
 * stay private to their followers until an admin approves them; the denylist still applies.
 *
 * <p>Re-reviews: each review records {@link #REVIEW_VERSION}. Topics placed by an older version
 * are reviewed again after startup, one at a time, so new subjects or a better prompt reach the
 * topics placed before them. They only move the topic and improve its search: see
 * {@link #review(int)} for why they don't delete on the model's word alone.
 */
public class TopicReviewer {

    private static final Logger log = LoggerFactory.getLogger(TopicReviewer.class);
    private static final Logger security = LoggerFactory.getLogger("security");

    /**
     * Raise this when the catalog or the prompt changes enough that older placements should be
     * redone. 2: sub-subjects in the prompt and the Cybersecurity, IT and AI subjects (2026-11-28).
     */
    public static final int REVIEW_VERSION = 2;

    // How many waiting topics a restart picks up at once; the rest wait for the next restart. The
    // same cap applies to re-reviews.
    static final int QUEUE_AT_STARTUP = 200;

    // One more try if the reply wasn't valid JSON; small models occasionally slip.
    static final int ATTEMPTS = 2;

    private final AiTopicRepository repository;
    private final Llm llm;
    // One thread, so only one review talks to the model at a time.
    private final Executor executor;
    private final AiTopicRepository.Limits limits;
    // so the same topic isn't queued twice (a restart scan racing a new add)
    private final Set<Integer> queued = ConcurrentHashMap.newKeySet();

    /** llm is null when OLLAMA_URL isn't set; nothing is reviewed then. */
    public TopicReviewer(AiTopicRepository repository, Llm llm, Executor executor) {
        this(repository, llm, executor, TopicFinder.LIMITS);
    }

    /** Tests pass small limits. */
    TopicReviewer(AiTopicRepository repository, Llm llm, Executor executor, AiTopicRepository.Limits limits) {
        this.repository = repository;
        this.llm = llm;
        this.executor = executor;
        this.limits = limits;
    }

    /**
     * Queues every topic that's still waiting for a review, e.g. ones added before a restart, then
     * starts re-reviewing the ones an older version placed.
     */
    public void queueWaiting() {
        if (llm == null) {
            return;
        }
        try {
            repository.unreviewed(QUEUE_AT_STARTUP).forEach(topic -> queue(topic.id()));
        } catch (RuntimeException e) {
            log.error("Couldn't load topics waiting for review", e);
        }
        queueNextStale(QUEUE_AT_STARTUP);
    }

    /** Queues one new topic for review. Returns right away. */
    void queue(int topicId) {
        if (llm == null || !queued.add(topicId)) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    review(topicId);
                } finally {
                    queued.remove(topicId);
                }
            });
        } catch (RejectedExecutionException e) {
            // Shutting down. It stays unreviewed in the database and is picked up next start.
            queued.remove(topicId);
        }
    }

    /**
     * Re-reviews older topics one task at a time: each finished one queues the next. A topic
     * someone types meanwhile lands in the executor between two of them, so it waits for at most
     * one re-review instead of the whole backlog. Stops at the first failure (Ollama down), and
     * the rest wait for the next start.
     */
    private void queueNextStale(int left) {
        if (left <= 0) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    Optional<AiTopicRepository.Pending> next = repository.nextStale(REVIEW_VERSION);
                    if (next.isPresent() && !queued.contains(next.get().id()) && review(next.get().id())) {
                        queueNextStale(left - 1);
                    }
                } catch (RuntimeException e) {
                    log.error("Couldn't load topics to review again", e);
                }
            });
        } catch (RejectedExecutionException e) {
            // Shutting down; the next start carries on.
        }
    }

    /**
     * Reviews one topic now, on this thread. Package-private so tests can run it directly.
     * Returns false if it couldn't be finished (the model was down), so it's tried again later.
     *
     * <p>A first review removes a topic the model flags, as before. A re-review doesn't: the
     * topic already passed a review, people may follow it and have its videos in their playlists,
     * and removing is permanent, so one flag from a small model isn't enough. It's held for an
     * admin instead: its followers keep it, but nobody else sees it until an admin decides. A
     * re-review does still remove anything the denylist now blocks, since that list is exact.
     *
     * <p>Unusable replies hold a new topic for an admin (failing closed: it was never checked),
     * but leave a re-reviewed topic as it is, since it already passed once.
     */
    boolean review(int topicId) {
        // Catch everything: this runs on a worker thread, where an exception would only be lost.
        try {
            Optional<AiTopicRepository.Pending> pending = repository.pending(topicId);
            if (pending.isEmpty()) {
                return true;
            }
            AiTopicRepository.Pending topic = pending.get();
            if (!topic.firstReview() && TopicDenylist.blocks(topic.name())) {
                remove(topic, "Removed automatically: the name is on the denylist.");
                return true;
            }
            Optional<TopicParser.Review> review = ask(topic.name());
            if (review.isEmpty()) {
                // Every reply was bad. Don't retry forever; and a topic nobody has checked yet
                // mustn't become public just because the model failed.
                if (topic.firstReview()) {
                    hold(topic, "unreadable_review");
                } else {
                    repository.markReviewed(topicId);
                }
                return true;
            }
            if (review.get().harmful()) {
                if (topic.firstReview()) {
                    remove(topic, "Removed automatically: the AI review flagged it as harmful.");
                } else {
                    hold(topic, "flagged_on_re_review");
                }
                return true;
            }
            repository.place(topicId, new AiTopicRepository.Placement(review.get().subject(),
                    review.get().subSubject(), review.get().searchQuery()), limits);
            return true;
        } catch (IOException e) {
            // Ollama is down or slow. It stays unreviewed and is tried again at the next start.
            log.warn("Topic review failed for topic {}: {}", topicId, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.error("Topic review failed for topic {}", topicId, e);
        }
        return false;
    }

    /** Removes and blocks the topic, and writes a security log line if it was still there. */
    private void remove(AiTopicRepository.Pending topic, String reason) {
        if (repository.removeFlagged(topic.id(), reason)) {
            security.warn("event=topic_flagged outcome=removed user={} detail=\"topic={}\"",
                    topic.createdBy() == null ? "-" : topic.createdBy(), topic.id());
        }
    }

    /** Hides the topic from everyone but its followers until an admin decides, and logs why. */
    private void hold(AiTopicRepository.Pending topic, String why) {
        if (repository.hold(topic.id())) {
            security.warn("event=topic_flagged outcome=held_for_admin user={} detail=\"topic={} reason={}\"",
                    topic.createdBy() == null ? "-" : topic.createdBy(), topic.id(), why);
        }
    }

    /** Asks the model about the topic, up to ATTEMPTS times. Empty if no reply could be read. */
    private Optional<TopicParser.Review> ask(String name) throws IOException, InterruptedException {
        // Only topics everyone can see: an unreviewed name must not be able to steer this review.
        String prompt = TopicPrompt.userMessage(name, AiTopicRepository.listedOnly(repository.catalog()));
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            Optional<TopicParser.Review> review = TopicParser.parse(llm.chat(TopicPrompt.SYSTEM, prompt, TopicPrompt.SCHEMA,
                    TopicPrompt.MAX_REPLY_TOKENS));
            if (review.isPresent()) {
                return review;
            }
        }
        return Optional.empty();
    }
}
