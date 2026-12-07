package edu.cpsc488.brainfeed.goal;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cpsc488.brainfeed.ApiException;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The goal check, the choices and the response body, without a server or database.
class GoalControllerTest {

    static final ObjectMapper JSON = new ObjectMapper();

    private static int parse(String json) throws Exception {
        return GoalController.dailyGoal(JSON.readTree(json));
    }

    @Test
    void theFourChoicesAreAccepted() throws Exception {
        for (int goal : new int[]{3, 5, 10, 20}) {
            assertEquals(goal, parse(String.valueOf(goal)));
            assertTrue(DailyGoal.isAllowed(goal));
        }
        assertEquals(List.of("Casual", "Regular", "Serious", "Intense"),
                DailyGoal.CHOICES.stream().map(DailyGoal.Choice::name).toList());
        assertTrue(DailyGoal.isAllowed(DailyGoal.DEFAULT));
    }

    @Test
    void anythingElseIsA400() {
        for (String json : new String[]{"0", "4", "21", "-5", "5.0", "5.5", "\"5\"", "true", "null", "[5]", "{}",
                "99999999999999999999"}) {
            ApiException e = assertThrows(ApiException.class, () -> parse(json), json);
            assertEquals(400, e.status(), json);
            assertEquals(GoalController.BAD_GOAL, e.getMessage(), json);
        }
        assertThrows(ApiException.class, () -> GoalController.dailyGoal(null));
        assertFalse(DailyGoal.isAllowed(7));
    }

    @Test
    void theBodyHasPlainDates() {
        LocalDate today = LocalDate.of(2026, 12, 7);
        Map<String, Object> body = GoalController.body(new GoalRepository.Status(today, 5, 4, 8, 1,
                List.of(LocalDate.of(2026, 12, 5))));
        assertEquals("2026-12-07", body.get("today"));
        assertEquals(5, body.get("dailyGoal"));
        assertEquals(4, body.get("doneToday"));
        assertEquals(false, body.get("met"));
        assertEquals(8, body.get("streak"));
        assertEquals(1, body.get("freezesHeld"));
        assertEquals(2, body.get("maxFreezes"));
        assertEquals(7, body.get("freezeEveryDays"));
        assertEquals(List.of("2026-12-05"), body.get("freezesUsed"));
        assertEquals(DailyGoal.CHOICES, body.get("choices"));
    }

    @Test
    void doingMoreThanTheGoalStillCountsAsMet() {
        assertTrue(new GoalRepository.Status(LocalDate.of(2026, 12, 7), 3, 7, 0, 0, List.of()).met());
        assertTrue(new GoalRepository.Status(LocalDate.of(2026, 12, 7), 3, 3, 0, 0, List.of()).met());
    }
}
