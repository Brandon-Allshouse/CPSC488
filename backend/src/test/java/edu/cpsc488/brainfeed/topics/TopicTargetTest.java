package edu.cpsc488.brainfeed.topics;

import edu.cpsc488.brainfeed.feed.Topic;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

// Where a review's answer puts a topic (AiTopicRepository.target). The model's words are only ever
// matched against the catalog, so these check it can't put a topic anywhere odd.
class TopicTargetTest {

    static final List<Topic> CATALOG = List.of(
            new Topic(1, "Math", null, false),
            new Topic(2, "Cybersecurity", null, false),
            new Topic(3, "Explore", null, false),
            new Topic(4, "Cooking", null, true),
            new Topic(10, "Calculus", 1, false),
            new Topic(11, "Security Certifications", 2, false),
            new Topic(12, "Comets", 1, true),
            new Topic(13, "Bread", 4, true),
            new Topic(50, "CISSP", 3, true));

    private static AiTopicRepository.Target target(String subject, String subSubject) {
        return AiTopicRepository.target(50, "CISSP", subject, subSubject, CATALOG);
    }

    @Test
    void aSubjectAndOneOfItsSubSubjects() {
        assertEquals(new AiTopicRepository.Target.Under(11), target("Cybersecurity", "Security Certifications"));
        // compared like names are: case, spacing and plurals don't matter
        assertEquals(new AiTopicRepository.Target.Under(11), target("cybersecurity", "security certification"));
    }

    @Test
    void justTheSubjectWhenTheSubSubjectIsMissingOrNotOneOfItsOwn() {
        assertEquals(new AiTopicRepository.Target.Under(2), target("Cybersecurity", null));
        assertEquals(new AiTopicRepository.Target.Under(2), target("Cybersecurity", "Underwater Basket Weaving"));
        // Calculus is real but belongs to Math
        assertEquals(new AiTopicRepository.Target.Under(2), target("Cybersecurity", "Calculus"));
    }

    @Test
    void aSeededSubSubjectGivenAsTheSubjectIsUsed() {
        assertEquals(new AiTopicRepository.Target.Under(11), target("Security Certifications", null));
    }

    @Test
    void typedTopicsNeverHoldOtherTopics() {
        // a typed topic as the subject, or as the sub-subject of an AI-made subject
        assertEquals(new AiTopicRepository.Target.Stay(), target("Comets", null));
        assertEquals(new AiTopicRepository.Target.Under(4), target("Cooking", "Bread"));
    }

    @Test
    void exploreDenylistedAndMissingSubjectsLeaveItAlone() {
        assertEquals(new AiTopicRepository.Target.Stay(), target("Explore", null));
        assertEquals(new AiTopicRepository.Target.Stay(), target("Nsfw", null));
        assertEquals(new AiTopicRepository.Target.Stay(), target(null, "Security Certifications"));
    }

    @Test
    void itsOwnNameMakesItASubject() {
        assertEquals(new AiTopicRepository.Target.OwnSubject(), target("cissp", null));
    }

    @Test
    void aNewSubjectOnlyIfItsABroadFieldName() {
        assertEquals(new AiTopicRepository.Target.NewSubject("Gardening"), target("Gardening", null));
        assertEquals(new AiTopicRepository.Target.Stay(), target("The Study Of Many Things", null));
        // a model talked into making a link-looking subject leaves the topic where it is
        assertEquals(new AiTopicRepository.Target.Stay(), target("http://evil.example", null));
    }

    @Test
    void aTopicNotEveryoneCanSeeNeverHoldsTheTopic() {
        // a typed subject still waiting for its review (or held for an admin): placing a topic
        // under it would put a visible topic under a hidden one
        List<Topic> catalog = new java.util.ArrayList<>(CATALOG);
        catalog.add(new Topic(60, "Pottery", null, true, true));
        assertEquals(new AiTopicRepository.Target.Stay(), AiTopicRepository.target(50, "CISSP", "Pottery", null, catalog));
    }

    @Test
    void listedOnlyDropsTopicsWaitingForReview() {
        List<Topic> catalog = List.of(new Topic(1, "Math", null, false), new Topic(60, "Pottery", null, true, true));
        assertEquals(List.of(new Topic(1, "Math", null, false)), AiTopicRepository.listedOnly(catalog));
    }
}
