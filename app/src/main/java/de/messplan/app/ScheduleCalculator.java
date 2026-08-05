package de.messplan.app;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class ScheduleCalculator {
    public static final Duration TURBO_LEAD_TIME = Duration.ofMinutes(40);

    private ScheduleCalculator() {
    }

    public static List<ScheduleEntry> calculate(
            ZonedDateTime startTime,
            List<MeasurementType> queue
    ) {
        if (queue == null) {
            throw new IllegalArgumentException("queue must not be null");
        }
        return calculate(startTime, queue, Collections.nCopies(queue.size(), null));
    }

    public static List<ScheduleEntry> calculate(
            ZonedDateTime startTime,
            List<MeasurementType> queue,
            List<ZonedDateTime> actualOpenTimes
    ) {
        if (queue == null) {
            throw new IllegalArgumentException("queue must not be null");
        }
        return calculate(
                startTime,
                queue,
                actualOpenTimes,
                Collections.nCopies(queue.size(), null),
                Collections.nCopies(queue.size(), null)
        );
    }

    public static List<ScheduleEntry> calculate(
            ZonedDateTime startTime,
            List<MeasurementType> queue,
            List<ZonedDateTime> actualOpenTimes,
            List<ZonedDateTime> actualTurboTimes
    ) {
        if (queue == null) {
            throw new IllegalArgumentException("queue must not be null");
        }
        return calculate(
                startTime,
                queue,
                actualOpenTimes,
                actualTurboTimes,
                Collections.nCopies(queue.size(), null)
        );
    }

    public static List<ScheduleEntry> calculate(
            ZonedDateTime startTime,
            List<MeasurementType> queue,
            List<ZonedDateTime> actualOpenTimes,
            List<ZonedDateTime> actualTurboTimes,
            List<ZonedDateTime> actualEndTimes
    ) {
        if (startTime == null) {
            throw new IllegalArgumentException("startTime must not be null");
        }
        if (queue == null) {
            throw new IllegalArgumentException("queue must not be null");
        }
        if (actualOpenTimes == null || actualOpenTimes.size() != queue.size()) {
            throw new IllegalArgumentException(
                    "actualOpenTimes must have the same size as queue");
        }
        if (actualTurboTimes == null || actualTurboTimes.size() != queue.size()) {
            throw new IllegalArgumentException(
                    "actualTurboTimes must have the same size as queue");
        }
        if (actualEndTimes == null || actualEndTimes.size() != queue.size()) {
            throw new IllegalArgumentException(
                    "actualEndTimes must have the same size as queue");
        }

        List<ScheduleEntry> result = new ArrayList<>();
        ZonedDateTime previousEnd = null;

        for (int index = 0; index < queue.size(); index++) {
            MeasurementType type = queue.get(index);
            if (type == null) {
                throw new IllegalArgumentException("queue must not contain null entries");
            }

            ZonedDateTime calculatedOpen = previousEnd == null ? startTime : previousEnd;
            ZonedDateTime calculatedTurbo = type == MeasurementType.SAMPLE
                    && previousEnd != null
                    ? previousEnd.minus(TURBO_LEAD_TIME)
                    : null;
            ZonedDateTime actualTurbo = type == MeasurementType.SAMPLE
                    ? actualTurboTimes.get(index)
                    : null;
            ZonedDateTime turboSwitch = actualTurbo == null
                    ? calculatedTurbo
                    : actualTurbo.withZoneSameInstant(startTime.getZone());
            ZonedDateTime openFromTurbo = actualTurbo == null
                    ? calculatedOpen
                    : calculatedTurbo == null
                            ? turboSwitch.plus(TURBO_LEAD_TIME)
                            : calculatedOpen.plus(Duration.between(
                                    calculatedTurbo,
                                    turboSwitch
                            ));
            ZonedDateTime actualOpen = type == MeasurementType.SAMPLE
                    ? actualOpenTimes.get(index)
                    : null;
            ZonedDateTime open = actualOpen == null
                    ? openFromTurbo
                    : actualOpen.withZoneSameInstant(startTime.getZone());
            ZonedDateTime calculatedEnd = open.plus(type.getDuration());
            ZonedDateTime actualEnd = actualEndTimes.get(index);
            ZonedDateTime end = actualEnd == null
                    ? calculatedEnd
                    : actualEnd.withZoneSameInstant(startTime.getZone());

            result.add(new ScheduleEntry(
                    type,
                    calculatedOpen,
                    open,
                    end,
                    turboSwitch,
                    actualOpen != null,
                    actualTurbo != null,
                    actualEnd != null
            ));
            previousEnd = end;
        }

        return Collections.unmodifiableList(result);
    }

    public static Duration totalDuration(List<MeasurementType> queue) {
        if (queue == null) {
            throw new IllegalArgumentException("queue must not be null");
        }
        Duration total = Duration.ZERO;
        for (MeasurementType type : queue) {
            if (type == null) {
                throw new IllegalArgumentException("queue must not contain null entries");
            }
            total = total.plus(type.getDuration());
        }
        return total;
    }

    public static final class ScheduleEntry {
        private final MeasurementType type;
        private final ZonedDateTime calculatedOpen;
        private final ZonedDateTime open;
        private final ZonedDateTime end;
        private final ZonedDateTime turboSwitch;
        private final boolean actualOpen;
        private final boolean actualTurbo;
        private final boolean actualEnd;

        ScheduleEntry(
                MeasurementType type,
                ZonedDateTime calculatedOpen,
                ZonedDateTime open,
                ZonedDateTime end,
                ZonedDateTime turboSwitch,
                boolean actualOpen,
                boolean actualTurbo,
                boolean actualEnd
        ) {
            this.type = type;
            this.calculatedOpen = calculatedOpen;
            this.open = open;
            this.end = end;
            this.turboSwitch = turboSwitch;
            this.actualOpen = actualOpen;
            this.actualTurbo = actualTurbo;
            this.actualEnd = actualEnd;
        }

        public MeasurementType getType() {
            return type;
        }

        public ZonedDateTime getCalculatedOpen() {
            return calculatedOpen;
        }

        public ZonedDateTime getOpen() {
            return open;
        }

        public ZonedDateTime getEnd() {
            return end;
        }

        public ZonedDateTime getTurboSwitch() {
            return turboSwitch;
        }

        public boolean hasActualOpen() {
            return actualOpen;
        }

        public boolean hasActualTurbo() {
            return actualTurbo;
        }

        public boolean hasActualEnd() {
            return actualEnd;
        }
    }
}
