package de.messplan.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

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

        ScheduleFileCodec.Plan decoded = ScheduleFileCodec.decode(
                ScheduleFileCodec.encode(original)
        );

        assertEquals(original.getStartEpochMillis(), decoded.getStartEpochMillis());
        assertEquals(true, decoded.isManualStart());
        assertEquals(285, decoded.getSmallCalMinutes());
        assertEquals(285, decoded.getBigCalMinutes());
        assertEquals(245, decoded.getSampleMinutes());
        assertEquals(2, decoded.getEntries().size());
        assertEquals(MeasurementType.SMALL_CAL, decoded.getEntries().get(0).getType());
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
        assertNull(decoded.getEntries().get(0).getEndEpochMillis());
        assertNull(decoded.getEntries().get(1).getEndEpochMillis());
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsUnknownFileFormat() {
        ScheduleFileCodec.decode("not an EDiTH file");
    }
}
