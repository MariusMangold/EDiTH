package de.messplan.app;

import static org.junit.Assert.assertEquals;

import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class ScheduleCalculatorTest {
    private final ZoneId zone = ZoneId.of("Europe/Berlin");
    private final EnumMap<MeasurementType, Duration> previous = new EnumMap<>(MeasurementType.class);

    @Before
    public void useFixedDurationsForScheduleExamples() {
        for (MeasurementType type : MeasurementType.values()) {
            previous.put(type, type.getDuration());
        }
        MeasurementType.SMALL_CAL.setDuration(Duration.ofMinutes(285));
        MeasurementType.BIG_CAL.setDuration(Duration.ofMinutes(285));
        MeasurementType.SAMPLE.setDuration(Duration.ofMinutes(245));
    }

    @After
    public void restoreDurations() {
        previous.forEach(MeasurementType::setDuration);
    }

    @Test
    public void calculatesMixedQueueSequentially() {
        ZonedDateTime start = ZonedDateTime.of(2026, 8, 4, 8, 0, 0, 0, zone);
        List<MeasurementType> queue = Arrays.asList(
                MeasurementType.SMALL_CAL,
                MeasurementType.BIG_CAL,
                MeasurementType.SAMPLE
        );

        List<ScheduleCalculator.ScheduleEntry> entries =
                ScheduleCalculator.calculate(start, queue);

        assertEquals("08:00", entries.get(0).getOpen().toLocalTime().toString());
        assertEquals("12:45", entries.get(0).getEnd().toLocalTime().toString());
        assertEquals(null, entries.get(0).getTurboSwitch());
        assertEquals("12:45", entries.get(1).getOpen().toLocalTime().toString());
        assertEquals("17:30", entries.get(1).getEnd().toLocalTime().toString());
        assertEquals(null, entries.get(1).getTurboSwitch());
        assertEquals("17:30", entries.get(2).getOpen().toLocalTime().toString());
        assertEquals("16:50", entries.get(2).getTurboSwitch().toLocalTime().toString());
        assertEquals("21:35", entries.get(2).getEnd().toLocalTime().toString());
    }

    @Test
    public void handlesMidnightRollover() {
        ZonedDateTime start = ZonedDateTime.of(2026, 8, 4, 22, 30, 0, 0, zone);

        ScheduleCalculator.ScheduleEntry entry = ScheduleCalculator.calculate(
                start,
                Collections.singletonList(MeasurementType.SMALL_CAL)
        ).get(0);

        assertEquals("2026-08-05T03:15", entry.getEnd().toLocalDateTime().toString());
        assertEquals(null, entry.getTurboSwitch());
    }

    @Test
    public void onlySampleActualOpenRecalculatesFollowingEntries() {
        ZonedDateTime start = ZonedDateTime.of(2026, 8, 4, 8, 0, 0, 0, zone);
        ZonedDateTime ignoredCalOpen = ZonedDateTime.of(
                2026, 8, 4, 13, 0, 0, 0, zone);
        ZonedDateTime actualSampleOpen = ZonedDateTime.of(
                2026, 8, 4, 18, 0, 0, 0, zone);
        List<MeasurementType> queue = Arrays.asList(
                MeasurementType.SMALL_CAL,
                MeasurementType.BIG_CAL,
                MeasurementType.SAMPLE,
                MeasurementType.SMALL_CAL
        );

        List<ScheduleCalculator.ScheduleEntry> entries = ScheduleCalculator.calculate(
                start,
                queue,
                Arrays.asList(null, ignoredCalOpen, actualSampleOpen, null)
        );

        assertEquals("12:45", entries.get(1).getOpen().toLocalTime().toString());
        assertEquals("17:30", entries.get(1).getEnd().toLocalTime().toString());
        assertEquals("18:00", entries.get(2).getOpen().toLocalTime().toString());
        assertEquals("16:50", entries.get(2).getTurboSwitch().toLocalTime().toString());
        assertEquals("22:05", entries.get(2).getEnd().toLocalTime().toString());
        assertEquals("22:05", entries.get(3).getOpen().toLocalTime().toString());
        assertEquals("2026-08-05T02:50", entries.get(3).getEnd()
                .toLocalDateTime().toString());
    }

    @Test
    public void firstSampleHasNoTurboSwitch() {
        ZonedDateTime start = ZonedDateTime.of(2026, 8, 4, 8, 0, 0, 0, zone);

        ScheduleCalculator.ScheduleEntry entry = ScheduleCalculator.calculate(
                start,
                Collections.singletonList(MeasurementType.SAMPLE)
        ).get(0);

        assertEquals(null, entry.getTurboSwitch());
    }

    @Test
    public void actualTurboForFirstSampleCreatesTurboAndMovesOpen() {
        ZonedDateTime start = ZonedDateTime.of(2026, 8, 4, 8, 0, 0, 0, zone);
        ZonedDateTime actualTurbo = ZonedDateTime.of(
                2026, 8, 4, 9, 10, 0, 0, zone);

        ScheduleCalculator.ScheduleEntry entry = ScheduleCalculator.calculate(
                start,
                Collections.singletonList(MeasurementType.SAMPLE),
                Collections.singletonList(null),
                Collections.singletonList(actualTurbo)
        ).get(0);

        assertEquals("09:10", entry.getTurboSwitch().toLocalTime().toString());
        assertEquals(true, entry.hasActualTurbo());
        assertEquals("09:50", entry.getOpen().toLocalTime().toString());
        assertEquals("13:55", entry.getEnd().toLocalTime().toString());
    }

    @Test
    public void actualTurboTimeShiftsSampleAndFollowingEntries() {
        ZonedDateTime start = ZonedDateTime.of(2026, 8, 4, 8, 0, 0, 0, zone);
        ZonedDateTime actualTurbo = ZonedDateTime.of(
                2026, 8, 4, 17, 10, 0, 0, zone);
        List<MeasurementType> queue = Arrays.asList(
                MeasurementType.SMALL_CAL,
                MeasurementType.BIG_CAL,
                MeasurementType.SAMPLE,
                MeasurementType.SMALL_CAL
        );

        List<ScheduleCalculator.ScheduleEntry> entries = ScheduleCalculator.calculate(
                start,
                queue,
                Arrays.asList(null, null, null, null),
                Arrays.asList(null, null, actualTurbo, null)
        );

        assertEquals("17:10", entries.get(2).getTurboSwitch().toLocalTime().toString());
        assertEquals(true, entries.get(2).hasActualTurbo());
        assertEquals("17:50", entries.get(2).getOpen().toLocalTime().toString());
        assertEquals("21:55", entries.get(2).getEnd().toLocalTime().toString());
        assertEquals("21:55", entries.get(3).getOpen().toLocalTime().toString());
        assertEquals("2026-08-05T02:40", entries.get(3).getEnd()
                .toLocalDateTime().toString());
    }

    @Test
    public void actualEndTimesForCalAndSampleShiftFollowingEntries() {
        ZonedDateTime start = ZonedDateTime.of(2026, 8, 4, 8, 0, 0, 0, zone);
        ZonedDateTime actualCalEnd = ZonedDateTime.of(
                2026, 8, 4, 12, 55, 0, 0, zone);
        ZonedDateTime actualSampleEnd = ZonedDateTime.of(
                2026, 8, 4, 17, 10, 0, 0, zone);
        List<MeasurementType> queue = Arrays.asList(
                MeasurementType.SMALL_CAL,
                MeasurementType.SAMPLE,
                MeasurementType.BIG_CAL
        );

        List<ScheduleCalculator.ScheduleEntry> entries = ScheduleCalculator.calculate(
                start,
                queue,
                Arrays.asList(null, null, null),
                Arrays.asList(null, null, null),
                Arrays.asList(actualCalEnd, actualSampleEnd, null)
        );

        assertEquals("12:55", entries.get(0).getEnd().toLocalTime().toString());
        assertEquals(true, entries.get(0).hasActualEnd());
        assertEquals("12:55", entries.get(1).getOpen().toLocalTime().toString());
        assertEquals("12:15", entries.get(1).getTurboSwitch().toLocalTime().toString());
        assertEquals("17:10", entries.get(1).getEnd().toLocalTime().toString());
        assertEquals(true, entries.get(1).hasActualEnd());
        assertEquals("17:10", entries.get(2).getOpen().toLocalTime().toString());
        assertEquals("21:55", entries.get(2).getEnd().toLocalTime().toString());
    }
}
