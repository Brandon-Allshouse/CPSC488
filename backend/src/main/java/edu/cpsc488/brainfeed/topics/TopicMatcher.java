package edu.cpsc488.brainfeed.topics;

import edu.cpsc488.brainfeed.feed.Topic;

import java.util.List;
import java.util.Optional;

/**
 * Finds the catalog topic someone meant when they typed a name, so "black hole", "Pre Algebra"
 * and "calculas" pick the topics we already have instead of adding near-copies. Tried in order:
 * <ol>
 *   <li>the same name, ignoring case, spacing and punctuation ({@link TopicNames#matchKey})</li>
 *   <li>the same name once words are made singular ("Black Hole" for "Black Holes")</li>
 *   <li>a small typo: an edit distance of 1 for names of 5 to 8 characters, 2 from 9 on, and
 *       none for 4 or fewer, since short words are too easy to confuse ("Java" and "Lava"). The
 *       first letter and every digit must match, so "Algebra 3" never becomes "Algebra 2".</li>
 * </ol>
 * A typo match can still be wrong ("Generics" is one letter from "Genetics"), so it's reported
 * as {@link Kind#SIMILAR} and the user can add their own spelling instead.
 *
 * <p>A topic still waiting for its AI review ({@link Topic#waiting()}) only matches the same name
 * or its plural, never a typo. The same name has to match, or the second person would make a
 * duplicate; but a typo match would show someone a name the review hasn't passed that they
 * never typed (SECURITY.md gap 17).
 */
final class TopicMatcher {

    /** How a match was found. */
    enum Kind {
        /** the same name, maybe in a different case or plural */
        EXACT,
        /** a likely typo of a catalog name */
        SIMILAR
    }

    /** The catalog topic found, and how. */
    record Match(Topic topic, Kind kind) {
    }

    /** Static helpers only. */
    private TopicMatcher() {
    }

    /** The best catalog match for {@code name}. With {@code allowTypos} false, only {@link Kind#EXACT}. */
    static Optional<Match> find(String name, List<Topic> catalog, boolean allowTypos) {
        String key = TopicNames.matchKey(name);
        // Each catalog name's keys are worked out once here and reused by the passes below. Making
        // them is the slow part (Unicode normalizing and regexes), and the catalog can reach
        // 2,000 names, so redoing it in every pass was most of the request's time.
        String[] keys = new String[catalog.size()];
        for (int i = 0; i < keys.length; i++) {
            keys[i] = TopicNames.matchKey(catalog.get(i).name());
            if (keys[i].equals(key)) {
                return Optional.of(new Match(catalog.get(i), Kind.EXACT));
            }
        }
        String singular = TopicNames.singularOfKey(key);
        String[] singulars = new String[keys.length];
        for (int i = 0; i < keys.length; i++) {
            singulars[i] = TopicNames.singularOfKey(keys[i]);
            if (samePlural(key, singular, keys[i], singulars[i])) {
                return Optional.of(new Match(catalog.get(i), Kind.EXACT));
            }
        }
        if (!allowTypos) {
            return Optional.empty();
        }
        String keyDigits = digits(key);
        Topic best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (int i = 0; i < keys.length; i++) {
            if (catalog.get(i).waiting()) {
                continue;
            }
            String otherKey = keys[i];
            int allowed = allowedDistance(Math.max(key.length(), otherKey.length()));
            if (allowed == 0 || !sameStart(key, otherKey) || !keyDigits.equals(digits(otherKey))) {
                continue;
            }
            // Both as typed and made singular, so "calculas" (whose singular is "calcula") still
            // finds "Calculus".
            int distance = Math.min(distance(key, otherKey, allowed), distance(singular, singulars[i], allowed));
            if (distance <= allowed && distance < bestDistance) {
                best = catalog.get(i);
                bestDistance = distance;
            }
        }
        return best == null ? Optional.empty() : Optional.of(new Match(best, Kind.SIMILAR));
    }

    // "Black Hole" and "Black Holes", and "Genetic" and "Genetics" (the singular rule leaves
    // words ending in "ics" alone, so that one needs the plain "add an s" check).
    private static boolean samePlural(String key, String singular, String otherKey, String otherSingular) {
        return otherSingular.equals(singular) || otherKey.equals(key + "s") || key.equals(otherKey + "s");
    }

    /** How many edits still count as a typo, for a name this long. */
    static int allowedDistance(int length) {
        if (length <= 4) {
            return 0;
        }
        return length <= 8 ? 1 : 2;
    }

    /** Whether both start with the same character, which a typo match requires. */
    private static boolean sameStart(String a, String b) {
        return !a.isEmpty() && !b.isEmpty() && a.charAt(0) == b.charAt(0);
    }

    // The ASCII digits, the same as replaceAll("\\D", "") but without compiling a regex per name.
    private static String digits(String text) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '0' && c <= '9') {
                out.append(c);
            }
        }
        return out.toString();
    }

    /**
     * Levenshtein distance (insert, delete or change one character), giving up early once it's
     * past {@code limit}, since we only care whether it's within the limit. Catalog names are at
     * most 50 characters, so this stays cheap even for 2,000 topics.
     */
    static int distance(String a, String b, int limit) {
        if (Math.abs(a.length() - b.length()) > limit) {
            return limit + 1;
        }
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            int rowMin = current[0];
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost);
                rowMin = Math.min(rowMin, current[j]);
            }
            if (rowMin > limit) {
                return limit + 1;
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length()];
    }
}
