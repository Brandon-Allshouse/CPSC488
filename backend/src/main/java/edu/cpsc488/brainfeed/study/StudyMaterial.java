package edu.cpsc488.brainfeed.study;

import java.util.List;
import java.util.Locale;

/**
 * A video's summary and quiz questions, written by the LLM and checked by {@link StudyParser}.
 * Every string here started as LLM output, so the frontend shows it as plain text only.
 *
 * @param source what the model read: the video's transcript or its description
 */
public record StudyMaterial(String summary, List<Question> questions, Source source) {

    /**
     * The quiz's shape: the model is asked for 5 questions of exactly 4 options each. The answer
     * routes, the parser and the quiz_attempts CHECKs in R__schema.sql all use these numbers.
     */
    public static final int MAX_QUESTIONS = 5;
    public static final int OPTIONS = 4;
    /**
     * Fewer usable questions than this and the reply counts as failed and is asked for again. A
     * one- or two-question quiz is what we're moving away from, so it isn't worth saving.
     */
    public static final int MIN_QUESTIONS = 3;

    /** One multiple-choice question. answerIndex points into options (0-3). */
    public record Question(String question, List<String> options, int answerIndex, String explanation) {
    }

    /** What the model wrote from. Saved in video_study.source and sent to the page in lowercase. */
    public enum Source {
        TRANSCRIPT,
        DESCRIPTION;

        /** The database value. NULL is a quiz from before transcripts, which all came from descriptions. */
        static Source fromDatabase(String value) {
            return "transcript".equals(value) ? TRANSCRIPT : DESCRIPTION;
        }

        /** The lowercase name stored in video_study.source and sent to the page. */
        String value() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** From the description: what every quiz was before transcripts, and what the parser starts with. */
    public StudyMaterial(String summary, List<Question> questions) {
        this(summary, questions, Source.DESCRIPTION);
    }

    /** A copy with another source. The parser can't know it, so the generator sets it before saving. */
    StudyMaterial withSource(Source newSource) {
        return new StudyMaterial(summary, questions, newSource);
    }
}
