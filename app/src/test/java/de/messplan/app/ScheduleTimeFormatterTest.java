package de.messplan.app;

import static org.junit.Assert.assertEquals;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.Test;

public class ScheduleTimeFormatterTest {
    private final ZoneId zone = ZoneId.of("Europe/Berlin");
    private final ZonedDateTime start =
            ZonedDateTime.of(2026, 8, 5, 12, 3, 0, 0, zone);

    @Test
    public void sameDayUsesOnlyTime() {
        assertEquals(
                "16:48",
                ScheduleTimeFormatter.format(
                        start,
                        ZonedDateTime.of(2026, 8, 5, 16, 48, 0, 0, zone),
                        false
                )
        );
    }

    @Test
    public void dateModeKeepsDateTogetherOnSecondLine() {
        assertEquals(
                "01:38\nAug\u00A006",
                ScheduleTimeFormatter.format(
                        start,
                        ZonedDateTime.of(2026, 8, 6, 1, 38, 0, 0, zone),
                        false
                )
        );
    }

    @Test
    public void dayOffsetModeCountsCalendarDaysFromStart() {
        assertEquals(
                "01:38\n+1",
                ScheduleTimeFormatter.format(
                        start,
                        ZonedDateTime.of(2026, 8, 6, 1, 38, 0, 0, zone),
                        true
                )
        );
        assertEquals(
                "05:43\n+2",
                ScheduleTimeFormatter.format(
                        start,
                        ZonedDateTime.of(2026, 8, 7, 5, 43, 0, 0, zone),
                        true
                )
        );
    }
}
