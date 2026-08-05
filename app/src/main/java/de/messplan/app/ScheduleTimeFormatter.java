package de.messplan.app;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

final class ScheduleTimeFormatter {
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);
    private static final DateTimeFormatter DATE_FORMAT =
            DateTimeFormatter.ofPattern("MMM dd", Locale.ENGLISH);
    private static final char NON_BREAKING_SPACE = '\u00A0';

    private ScheduleTimeFormatter() {
    }

    static String format(
            ZonedDateTime start,
            ZonedDateTime moment,
            boolean useDayOffsets
    ) {
        String time = TIME_FORMAT.format(moment);
        long dayOffset = ChronoUnit.DAYS.between(
                start.toLocalDate(),
                moment.toLocalDate()
        );
        if (dayOffset == 0) {
            return time;
        }

        String secondLine;
        if (useDayOffsets) {
            secondLine = dayOffset > 0 ? "+" + dayOffset : String.valueOf(dayOffset);
        } else {
            secondLine = DATE_FORMAT.format(moment)
                    .replace(' ', NON_BREAKING_SPACE);
        }
        return time + "\n" + secondLine;
    }
}
