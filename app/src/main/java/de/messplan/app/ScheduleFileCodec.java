package de.messplan.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class ScheduleFileCodec {
    public static final String MIME_TYPE = "application/vnd.edith.plan";
    public static final String FILE_EXTENSION = ".edith";

    private static final String HEADER_V1 = "EDITH_PLAN_V1";
    private static final String HEADER_V2 = "EDITH_PLAN_V2";
    private static final String HEADER_V3 = "EDITH_PLAN_V3";
    static final int MAX_NAME_LENGTH = 256;
    private static final int MAX_ENTRIES = 500;
    private static final int MAX_DURATION_MINUTES = 7 * 24 * 60;

    private ScheduleFileCodec() {
    }

    public static String encode(Plan plan) {
        validatePlan(plan);
        StringBuilder content = new StringBuilder();
        boolean hasNames = plan.getEntries().stream().anyMatch(entry -> !entry.getCustomName().isEmpty());
        content.append(hasNames ? HEADER_V3 : HEADER_V2).append('\n');
        content.append("start_epoch=").append(plan.getStartEpochMillis()).append('\n');
        content.append("manual_start=").append(plan.isManualStart()).append('\n');
        content.append("small_cal_minutes=")
                .append(plan.getSmallCalMinutes()).append('\n');
        content.append("big_cal_minutes=")
                .append(plan.getBigCalMinutes()).append('\n');
        content.append("sample_minutes=").append(plan.getSampleMinutes()).append('\n');
        for (Entry entry : plan.getEntries()) {
            content.append("entry=")
                    .append(entry.getType().name()).append('|')
                    .append(nullableLong(entry.getOpenEpochMillis())).append('|')
                    .append(nullableLong(entry.getTurboEpochMillis())).append('|')
                    .append(nullableLong(entry.getEndEpochMillis()));
            if (hasNames) {
                content.append('|').append(entry.getCustomName());
            }
            content.append('\n');
        }
        return content.toString();
    }

    public static Plan decode(String content) {
        if (content == null) {
            throw new IllegalArgumentException("Plan content must not be null");
        }
        String[] lines = content.replace("\r\n", "\n").split("\n");
        boolean versionOne = lines.length >= 6 && HEADER_V1.equals(lines[0]);
        boolean versionTwo = lines.length >= 6 && HEADER_V2.equals(lines[0]);
        boolean versionThree = lines.length >= 6 && HEADER_V3.equals(lines[0]);
        if (!versionOne && !versionTwo && !versionThree) {
            throw new IllegalArgumentException("Unsupported EDiTH plan format");
        }

        long startEpochMillis = parsePositiveLong(lines[1], "start_epoch");
        boolean manualStart = parseBoolean(lines[2], "manual_start");
        int smallCalMinutes = parseDuration(lines[3], "small_cal_minutes");
        int bigCalMinutes = parseDuration(lines[4], "big_cal_minutes");
        int sampleMinutes = parseDuration(lines[5], "sample_minutes");

        List<Entry> entries = new ArrayList<>();
        for (int index = 6; index < lines.length; index++) {
            String line = lines[index].trim();
            if (line.isEmpty()) {
                continue;
            }
            if (!line.startsWith("entry=")) {
                throw new IllegalArgumentException("Unknown EDiTH plan field");
            }
            if (entries.size() >= MAX_ENTRIES) {
                throw new IllegalArgumentException("EDiTH plan contains too many entries");
            }
            // The final V3 field is free text and can itself contain a pipe.
            String[] values = line.substring("entry=".length()).split("\\|", versionThree ? 5 : -1);
            int expectedValues = versionThree ? 5 : versionTwo ? 4 : 3;
            if (values.length != expectedValues) {
                throw new IllegalArgumentException("Invalid EDiTH plan entry");
            }
            MeasurementType type;
            try {
                type = MeasurementType.valueOf(values[0]);
            } catch (IllegalArgumentException exception) {
                throw new IllegalArgumentException("Unknown measurement type", exception);
            }
            Long openEpochMillis = parseNullablePositiveLong(values[1]);
            Long turboEpochMillis = parseNullablePositiveLong(values[2]);
            Long endEpochMillis = versionOne
                    ? null
                    : parseNullablePositiveLong(values[3]);
            if (type != MeasurementType.SAMPLE
                    && (openEpochMillis != null || turboEpochMillis != null)) {
                throw new IllegalArgumentException(
                        "Cal entries cannot contain Open or Turbo overrides");
            }
            entries.add(new Entry(
                    type,
                    openEpochMillis,
                    turboEpochMillis,
                    endEpochMillis,
                    versionThree ? values[4] : ""
            ));
        }

        Plan plan = new Plan(
                startEpochMillis,
                manualStart,
                smallCalMinutes,
                bigCalMinutes,
                sampleMinutes,
                entries
        );
        validatePlan(plan);
        return plan;
    }

    private static String nullableLong(Long value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static long parsePositiveLong(String line, String key) {
        String prefix = key + "=";
        if (!line.startsWith(prefix)) {
            throw new IllegalArgumentException("Missing EDiTH plan field: " + key);
        }
        Long value = parseNullablePositiveLong(line.substring(prefix.length()));
        if (value == null) {
            throw new IllegalArgumentException("Missing value for: " + key);
        }
        return value;
    }

    private static Long parseNullablePositiveLong(String value) {
        if (value.isEmpty()) {
            return null;
        }
        try {
            long parsed = Long.parseLong(value);
            if (parsed <= 0) {
                throw new IllegalArgumentException("Time values must be positive");
            }
            return parsed;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Invalid numeric value", exception);
        }
    }

    private static boolean parseBoolean(String line, String key) {
        String prefix = key + "=";
        if (!line.startsWith(prefix)) {
            throw new IllegalArgumentException("Missing EDiTH plan field: " + key);
        }
        String value = line.substring(prefix.length());
        if ("true".equals(value)) {
            return true;
        }
        if ("false".equals(value)) {
            return false;
        }
        throw new IllegalArgumentException("Invalid boolean value");
    }

    private static int parseDuration(String line, String key) {
        long value = parsePositiveLong(line, key);
        if (value > MAX_DURATION_MINUTES) {
            throw new IllegalArgumentException("Duration is too large");
        }
        return (int) value;
    }

    private static void validatePlan(Plan plan) {
        if (plan == null || plan.getStartEpochMillis() <= 0) {
            throw new IllegalArgumentException("Invalid EDiTH plan");
        }
        validateDuration(plan.getSmallCalMinutes());
        validateDuration(plan.getBigCalMinutes());
        validateDuration(plan.getSampleMinutes());
        if (plan.getEntries() == null || plan.getEntries().size() > MAX_ENTRIES) {
            throw new IllegalArgumentException("Invalid number of entries");
        }
        for (Entry entry : plan.getEntries()) {
            if (entry == null || entry.getType() == null) {
                throw new IllegalArgumentException("Invalid EDiTH plan entry");
            }
            if (entry.getType() != MeasurementType.SAMPLE
                    && (entry.getOpenEpochMillis() != null
                    || entry.getTurboEpochMillis() != null)) {
                throw new IllegalArgumentException(
                        "Cal entries cannot contain Open or Turbo overrides");
            }
            validateOptionalTime(entry.getOpenEpochMillis());
            validateOptionalTime(entry.getTurboEpochMillis());
            validateOptionalTime(entry.getEndEpochMillis());
        }
    }

    private static void validateDuration(int minutes) {
        if (minutes <= 0 || minutes > MAX_DURATION_MINUTES) {
            throw new IllegalArgumentException("Invalid duration");
        }
    }

    private static void validateOptionalTime(Long epochMillis) {
        if (epochMillis != null && epochMillis <= 0) {
            throw new IllegalArgumentException("Invalid event time");
        }
    }

    public static final class Plan {
        private final long startEpochMillis;
        private final boolean manualStart;
        private final int smallCalMinutes;
        private final int bigCalMinutes;
        private final int sampleMinutes;
        private final List<Entry> entries;

        public Plan(
                long startEpochMillis,
                boolean manualStart,
                int smallCalMinutes,
                int bigCalMinutes,
                int sampleMinutes,
                List<Entry> entries
        ) {
            this.startEpochMillis = startEpochMillis;
            this.manualStart = manualStart;
            this.smallCalMinutes = smallCalMinutes;
            this.bigCalMinutes = bigCalMinutes;
            this.sampleMinutes = sampleMinutes;
            this.entries = entries == null
                    ? null
                    : Collections.unmodifiableList(new ArrayList<>(entries));
        }

        public long getStartEpochMillis() {
            return startEpochMillis;
        }

        public boolean isManualStart() {
            return manualStart;
        }

        public int getSmallCalMinutes() {
            return smallCalMinutes;
        }

        public int getBigCalMinutes() {
            return bigCalMinutes;
        }

        public int getSampleMinutes() {
            return sampleMinutes;
        }

        public List<Entry> getEntries() {
            return entries;
        }
    }

    public static final class Entry {
        private final MeasurementType type;
        private final Long openEpochMillis;
        private final Long turboEpochMillis;
        private final Long endEpochMillis;
        private final String customName;

        public Entry(
                MeasurementType type,
                Long openEpochMillis,
                Long turboEpochMillis
        ) {
            this(type, openEpochMillis, turboEpochMillis, null);
        }

        public Entry(
                MeasurementType type,
                Long openEpochMillis,
                Long turboEpochMillis,
                Long endEpochMillis
        ) {
            this(type, openEpochMillis, turboEpochMillis, endEpochMillis, "");
        }

        public Entry(MeasurementType type, Long openEpochMillis, Long turboEpochMillis,
                     Long endEpochMillis, String customName) {
            this.type = type;
            this.openEpochMillis = openEpochMillis;
            this.turboEpochMillis = turboEpochMillis;
            this.endEpochMillis = endEpochMillis;
            this.customName = normalizeName(customName);
            if (this.customName.length() > MAX_NAME_LENGTH
                    || (type == MeasurementType.SAMPLE && !this.customName.isEmpty())) {
                throw new IllegalArgumentException("Invalid calibration name");
            }
        }

        static String normalizeName(String value) {
            return value.replace('\r', ' ').replace('\n', ' ').trim();
        }

        public String getCustomName() {
            return customName;
        }

        public MeasurementType getType() {
            return type;
        }

        public Long getOpenEpochMillis() {
            return openEpochMillis;
        }

        public Long getTurboEpochMillis() {
            return turboEpochMillis;
        }

        public Long getEndEpochMillis() {
            return endEpochMillis;
        }
    }
}
