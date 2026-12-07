package edu.cpsc488.brainfeed.study;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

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
     * The quiz's shape: the model is asked for 5 questions of at most 4 options each (true/false
     * has 2). The answer routes, the parser and the quiz_attempts CHECKs in R__schema.sql all use
     * these numbers.
     */
    public static final int MAX_QUESTIONS = 5;
    public static final int OPTIONS = 4;
    /**
     * Fewer usable questions than this and the reply counts as failed and is asked for again. A
     * one- or two-question quiz is what we're moving away from, so it isn't worth saving.
     */
    public static final int MIN_QUESTIONS = 3;

    /** The two options of every true/false question, always in this order (True is choice 0). */
    public static final List<String> TRUE_FALSE = List.of("True", "False");
    /** How a fill-in-the-blank question marks its blank, in stored and shown text. */
    public static final String BLANK = "____";

    /**
     * What kind of question it is. Saved in each question's JSON as "type" and sent to the page.
     * Every kind is answered by picking one option, so scoring, quiz_attempts, checkpoints and
     * Review treat them all alike; only the number of options differs.
     */
    public enum Type {
        MULTIPLE_CHOICE("multiple_choice", 4),
        /** A statement to judge: the options are always {@link #TRUE_FALSE}. */
        TRUE_FALSE("true_false", 2),
        /** A sentence with one {@link #BLANK} and a word bank of 4 short options. */
        FILL_BLANK("fill_blank", 4);

        private final String value;
        private final int options;

        Type(String value, int options) {
            this.value = value;
            this.options = options;
        }

        /** The JSON value: multiple_choice, true_false or fill_blank. */
        @JsonValue
        public String value() {
            return value;
        }

        /** How many options a question of this kind has. */
        public int options() {
            return options;
        }

        /**
         * Reads the JSON value. Missing (null) is multiple choice: every quiz saved before types
         * existed was. Anything unknown is refused, so a bad row fails loudly instead of being
         * graded as the wrong kind.
         */
        @JsonCreator
        public static Type fromValue(String value) {
            if (value == null) {
                return MULTIPLE_CHOICE;
            }
            for (Type type : values()) {
                if (type.value.equals(value)) {
                    return type;
                }
            }
            throw new IllegalArgumentException("Unknown question type: " + value);
        }
    }

    /**
     * One question. answerIndex points into options (0-3, or 0-1 for true/false). A question read
     * from a quiz saved before types existed has no type, which means multiple choice.
     */
    public record Question(String question, List<String> options, int answerIndex, String explanation, Type type) {
        public Question {
            type = type == null ? Type.MULTIPLE_CHOICE : type;
        }

        /** A multiple-choice question, the kind every older quiz has. */
        public Question(String question, List<String> options, int answerIndex, String explanation) {
            this(question, options, answerIndex, explanation, Type.MULTIPLE_CHOICE);
        }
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
