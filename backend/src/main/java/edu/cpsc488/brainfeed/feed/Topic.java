package edu.cpsc488.brainfeed.feed;

/**
 * A topic users can pick as an interest. Subjects (Math) have a null {@code parentId};
 * sub-subjects (Algebra 2) have their subject's id. {@code ai} is true for topics a user added
 * with the AI topic finder; the frontend marks those. {@code waiting} is true for a typed topic
 * the AI review hasn't passed yet: only the people who follow it can see it until then. The
 * YouTube search query stays server-side, and so does who added it.
 */
public record Topic(int id, String name, Integer parentId, boolean ai, boolean waiting) {

    /** A topic everyone can see. */
    public Topic(int id, String name, Integer parentId, boolean ai) {
        this(id, name, parentId, ai, false);
    }
}
