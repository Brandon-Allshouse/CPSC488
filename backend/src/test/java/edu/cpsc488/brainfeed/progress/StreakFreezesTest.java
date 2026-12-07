package edu.cpsc488.brainfeed.progress;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The freeze rules on their own, no database.
class StreakFreezesTest {

    static final LocalDate DEC_7 = LocalDate.of(2026, 12, 7);

    @Test
    void answeringTodayOrYesterdayMissesNothing() {
        for (LocalDate last : new LocalDate[]{DEC_7, DEC_7.minusDays(1)}) {
            StreakFreezes.Plan plan = StreakFreezes.plan(last, 2, DEC_7);
            assertTrue(plan.frozenDays().isEmpty());
            assertTrue(plan.saved());
        }
    }

    @Test
    void oneMissedDayUsesOneFreeze() {
        StreakFreezes.Plan plan = StreakFreezes.plan(LocalDate.of(2026, 12, 4), 2, LocalDate.of(2026, 12, 6));
        assertEquals(List.of(LocalDate.of(2026, 12, 5)), plan.frozenDays());
        assertTrue(plan.saved());
    }

    @Test
    void twoMissedDaysUseBothFreezesOldestFirst() {
        StreakFreezes.Plan plan = StreakFreezes.plan(LocalDate.of(2026, 12, 3), 2, LocalDate.of(2026, 12, 6));
        assertEquals(List.of(LocalDate.of(2026, 12, 4), LocalDate.of(2026, 12, 5)), plan.frozenDays());
        assertTrue(plan.saved());
    }

    @Test
    void moreMissedDaysThanFreezesSpendsThemAndTheStreakStillEnds() {
        // the same as if a freeze had been spent each midnight until they ran out
        StreakFreezes.Plan plan = StreakFreezes.plan(LocalDate.of(2026, 12, 1), 2, LocalDate.of(2026, 12, 6));
        assertEquals(List.of(LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 3)), plan.frozenDays());
        assertFalse(plan.saved());

        StreakFreezes.Plan oneShort = StreakFreezes.plan(LocalDate.of(2026, 12, 3), 1, LocalDate.of(2026, 12, 6));
        assertEquals(List.of(LocalDate.of(2026, 12, 4)), oneShort.frozenDays());
        assertFalse(oneShort.saved());
    }

    @Test
    void noFreezesMeansAMissedDayEndsTheStreak() {
        StreakFreezes.Plan plan = StreakFreezes.plan(DEC_7.minusDays(2), 0, DEC_7);
        assertTrue(plan.frozenDays().isEmpty());
        assertFalse(plan.saved());
    }

    @Test
    void aClockThatWentBackwardsMissesNothing() {
        StreakFreezes.Plan plan = StreakFreezes.plan(DEC_7.plusDays(3), 2, DEC_7);
        assertTrue(plan.frozenDays().isEmpty());
        assertTrue(plan.saved());
    }

    @Test
    void daysAreUtcDaysSoOneSecondPastMidnightIsTheNextDay() {
        LocalDate lastSecondOfDec5 = LocalDate.ofInstant(Instant.parse("2026-12-05T23:59:59Z"), ZoneOffset.UTC);
        LocalDate firstSecondOfDec7 = LocalDate.ofInstant(Instant.parse("2026-12-07T00:00:00Z"), ZoneOffset.UTC);
        // Dec 6 is missed even though the two moments are only 24 hours and one second apart
        assertEquals(List.of(LocalDate.of(2026, 12, 6)), StreakFreezes.plan(lastSecondOfDec5, 1, firstSecondOfDec7).frozenDays());
        // and just before midnight on Dec 6 nothing is missed yet
        LocalDate lastSecondOfDec6 = LocalDate.ofInstant(Instant.parse("2026-12-06T23:59:59Z"), ZoneOffset.UTC);
        assertTrue(StreakFreezes.plan(lastSecondOfDec5, 1, lastSecondOfDec6).frozenDays().isEmpty());
    }

    @Test
    void crossingAMonthAndYearEnd() {
        StreakFreezes.Plan plan = StreakFreezes.plan(LocalDate.of(2026, 12, 30), 2, LocalDate.of(2027, 1, 2));
        assertEquals(List.of(LocalDate.of(2026, 12, 31), LocalDate.of(2027, 1, 1)), plan.frozenDays());
        assertTrue(plan.saved());
    }

    @Test
    void aStreakIsAliveWhenItsFreezesCoverTheMissedDays() {
        assertTrue(StreakFreezes.isAlive(DEC_7, 0, DEC_7));
        assertTrue(StreakFreezes.isAlive(DEC_7.minusDays(1), 0, DEC_7));
        assertFalse(StreakFreezes.isAlive(DEC_7.minusDays(2), 0, DEC_7));
        assertTrue(StreakFreezes.isAlive(DEC_7.minusDays(2), 1, DEC_7));
        assertTrue(StreakFreezes.isAlive(DEC_7.minusDays(3), 2, DEC_7));
        assertFalse(StreakFreezes.isAlive(DEC_7.minusDays(4), 2, DEC_7));
        assertFalse(StreakFreezes.isAlive(DEC_7.minusDays(3), 1, DEC_7));
    }
}
