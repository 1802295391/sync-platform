package com.sync.api.service;

import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import static org.junit.jupiter.api.Assertions.*;

class CronSupportTest {

    @Test
    void normalize_fiveFields_prependsSeconds() {
        assertEquals("0 0 2 * * *", CronSupport.normalize("0 2 * * *"));
    }

    @Test
    void normalize_sixFields_unchanged() {
        assertEquals("0 0 2 * * *", CronSupport.normalize("0 0 2 * * *"));
    }

    @Test
    void normalize_collapsesExtraSpaces() {
        assertEquals("0 30 9 * * 1", CronSupport.normalize("30   9 * * 1"));
    }

    @Test
    void isValid_acceptsFiveAndSixFields() {
        assertTrue(CronSupport.isValid("0 2 * * *"));
        assertTrue(CronSupport.isValid("0 0 2 * * *"));
    }

    @Test
    void isValid_rejectsGarbageAndNull() {
        assertFalse(CronSupport.isValid("not a cron"));
        assertFalse(CronSupport.isValid(null));
        assertFalse(CronSupport.isValid(""));
    }

    @Test
    void next_dailyAt2_returnsSameDay0200() {
        LocalDateTime base = LocalDateTime.of(2026, 6, 13, 1, 0, 0);
        assertEquals(LocalDateTime.of(2026, 6, 13, 2, 0, 0),
                CronSupport.next("0 2 * * *", base));
    }

    @Test
    void next_dailyAt2_afterTime_rollsToNextDay() {
        LocalDateTime base = LocalDateTime.of(2026, 6, 13, 3, 0, 0);
        assertEquals(LocalDateTime.of(2026, 6, 14, 2, 0, 0),
                CronSupport.next("0 2 * * *", base));
    }
}
