package edu.cpsc488.brainfeed.study;

import edu.cpsc488.brainfeed.ApiException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

// The report input checks on their own, without a database or server.
class QuizReportControllerTest {

    @Test
    void onlyTheListedReasonsAreAccepted() {
        for (String reason : QuizReportController.REASONS) {
            assertEquals(reason, QuizReportController.checkReason(reason));
        }
        for (String bad : new String[]{null, "", "WRONG_ANSWER", "spam", "wrong_answer "}) {
            assertEquals(400, assertThrows(ApiException.class, () -> QuizReportController.checkReason(bad)).status());
        }
    }

    @Test
    void detailsBecomeOneTidyLine() {
        assertEquals("The answer is B", QuizReportController.cleanDetails("  The answer\r\n is B  "));
        // invisible characters can't hide words from the admin
        assertEquals("sunlight", QuizReportController.cleanDetails("sun​light﻿"));
        assertEquals("a b", QuizReportController.cleanDetails("a\u0000b"));
        assertNull(QuizReportController.cleanDetails(null));
        assertNull(QuizReportController.cleanDetails(" \n\t "));
    }

    @Test
    void tooLongIsRefusedNotCut() {
        String max = "x".repeat(QuizReportController.MAX_DETAILS);
        assertEquals(max, QuizReportController.cleanDetails(max));
        // whitespace that's trimmed away doesn't count
        assertEquals(max, QuizReportController.cleanDetails("  " + max + "  "));
        assertEquals(400, assertThrows(ApiException.class,
                () -> QuizReportController.cleanDetails(max + "x")).status());
    }
}
