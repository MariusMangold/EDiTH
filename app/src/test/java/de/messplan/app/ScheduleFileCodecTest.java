package de.messplan.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import org.junit.Test;

public class ScheduleFileCodecTest {
    @Test
    public void roundTripsPlanData() {
        ScheduleFileCodec.Plan original = new ScheduleFileCodec.Plan(
                1_786_000_000_000L,
                true,
                285,
                285,
                245,
                Arrays.asList(
                        new ScheduleFileCodec.Entry(
                                MeasurementType.SMALL_CAL,
                                null,
                                null,
                                1_786_017_900_000L
                        ),
                        new ScheduleFileCodec.Entry(
                                MeasurementType.SAMPLE,
                                1_786_020_000_000L,
                                1_786_017_600_000L,
                                1_786_034_700_000L
                        )
                )
        );

        String encoded = ScheduleFileCodec.encode(original);
        assertTrue(encoded.startsWith("EDITH_PLAN_V2\n"));
        ScheduleFileCodec.Plan decoded = ScheduleFileCodec.decode(encoded);

        assertEquals(original.getStartEpochMillis(), decoded.getStartEpochMillis());
        assertEquals(true, decoded.isManualStart());
        assertEquals(285, decoded.getSmallCalMinutes());
        assertEquals(285, decoded.getBigCalMinutes());
        assertEquals(245, decoded.getSampleMinutes());
        assertEquals(2, decoded.getEntries().size());
        assertEquals(MeasurementType.SMALL_CAL, decoded.getEntries().get(0).getType());
        assertEquals("", decoded.getEntries().get(0).getCustomName());
        assertNull(decoded.getEntries().get(0).getOpenEpochMillis());
        assertEquals(
                Long.valueOf(1_786_017_900_000L),
                decoded.getEntries().get(0).getEndEpochMillis()
        );
        assertEquals(MeasurementType.SAMPLE, decoded.getEntries().get(1).getType());
        assertEquals(
                Long.valueOf(1_786_020_000_000L),
                decoded.getEntries().get(1).getOpenEpochMillis()
        );
        assertEquals(
                Long.valueOf(1_786_017_600_000L),
                decoded.getEntries().get(1).getTurboEpochMillis()
        );
        assertEquals(
                Long.valueOf(1_786_034_700_000L),
                decoded.getEntries().get(1).getEndEpochMillis()
        );
    }

    @Test
    public void loadsVersionOnePlansWithoutEndOverrides() {
        String versionOne = "EDITH_PLAN_V1\n"
                + "start_epoch=1786000000000\n"
                + "manual_start=true\n"
                + "small_cal_minutes=285\n"
                + "big_cal_minutes=285\n"
                + "sample_minutes=245\n"
                + "entry=SMALL_CAL||\n"
                + "entry=SAMPLE|1786020000000|1786017600000\n";

        ScheduleFileCodec.Plan decoded = ScheduleFileCodec.decode(versionOne);

        assertEquals(2, decoded.getEntries().size());
        assertEquals("", decoded.getEntries().get(0).getCustomName());
        assertNull(decoded.getEntries().get(0).getEndEpochMillis());
        assertNull(decoded.getEntries().get(1).getEndEpochMillis());
    }

    @Test
    public void namedPlanKeepsUnicodeSeparatorsDuplicateEntriesAndEventTimes() {
        String name = "He | Ä-12, Δ |";
        long end = 1_786_017_900_000L;
        ScheduleFileCodec.Plan original = new ScheduleFileCodec.Plan(1_786_000_000_000L,
                true, 285, 290, 245, Arrays.asList(
                        new ScheduleFileCodec.Entry(MeasurementType.BIG_CAL, null, null, end, name),
                        new ScheduleFileCodec.Entry(MeasurementType.BIG_CAL, null, null),
                        new ScheduleFileCodec.Entry(MeasurementType.SMALL_CAL, null, null, null, "Ne"),
                        new ScheduleFileCodec.Entry(MeasurementType.SAMPLE, null, null),
                        new ScheduleFileCodec.Entry(MeasurementType.SAMPLE, 1L, 2L, end, "Süd | 3")));

        String encoded = ScheduleFileCodec.encode(original);
        assertTrue(encoded.startsWith("EDITH_PLAN_V3\n"));
        ScheduleFileCodec.Plan decoded = ScheduleFileCodec.decode(encoded);
        assertEquals(name, decoded.getEntries().get(0).getCustomName());
        assertEquals(Long.valueOf(end), decoded.getEntries().get(0).getEndEpochMillis());
        assertEquals("", decoded.getEntries().get(1).getCustomName());
        assertEquals("Ne", decoded.getEntries().get(2).getCustomName());
        assertEquals("", decoded.getEntries().get(3).getCustomName());
        assertEquals("Süd | 3", decoded.getEntries().get(4).getCustomName());
        assertEquals(Long.valueOf(1), decoded.getEntries().get(4).getOpenEpochMillis());
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsUnknownFileFormat() {
        ScheduleFileCodec.decode("not an EDiTH file");
    }
}
