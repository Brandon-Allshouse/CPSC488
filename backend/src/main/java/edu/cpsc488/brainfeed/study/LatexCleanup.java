package edu.cpsc488.brainfeed.study;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * Removes summaries and quizzes saved with LaTeX ("$\frac{1}{2}$"), so they're written again the
 * next time someone opens the video. New replies with LaTeX have been refused since the parser
 * started checking for it ({@link StudyParser#hasLatex}), but ones saved before then still show
 * the raw commands. Runs once at startup; after the first run it normally finds nothing.
 *
 * <p>Deleting works like an admin's "rewrite quiz": points already earned stay, and the new quiz
 * can be answered again.
 */
public class LatexCleanup implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(LatexCleanup.class);

    private final StudyRepository repository;

    /** Wired up in App. */
    public LatexCleanup(StudyRepository repository) {
        this.repository = repository;
    }

    /** Never throws: a failed run only means the old quizzes stay until the next startup. */
    @Override
    public void run() {
        try {
            int removed = removeOld();
            if (removed > 0) {
                log.info("Removed {} saved summaries with LaTeX in them; they'll be written again when opened", removed);
            }
        } catch (RuntimeException e) {
            log.error("Couldn't check saved summaries for LaTeX; trying again at the next startup", e);
        }
    }

    /** Finds and deletes the saved summaries and quizzes with LaTeX. Returns how many were deleted. */
    int removeOld() {
        List<StudyRepository.Saved> withLatex = repository.findSaved(StudyParser::hasLatex);
        return repository.deleteSaved(withLatex);
    }
}
