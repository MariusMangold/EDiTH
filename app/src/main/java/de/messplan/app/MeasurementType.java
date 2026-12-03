package de.messplan.app;

import java.time.Duration;

public enum MeasurementType {
    SMALL_CAL("Small cal", PlannerDurationDefaults.SMALL_CAL_MINUTES),
    BIG_CAL("Big cal", PlannerDurationDefaults.BIG_CAL_MINUTES),
    SAMPLE("Sample", PlannerDurationDefaults.SAMPLE_MINUTES);

    private final String displayName;
    private final int defaultMinutes;
    private Duration duration;

    MeasurementType(String displayName, int defaultMinutes) {
        this.displayName = displayName;
        this.defaultMinutes = defaultMinutes;
        this.duration = Duration.ofMinutes(defaultMinutes);
    }

    int getDefaultMinutes() {
        return defaultMinutes;
    }

    public String getDisplayName() {
        return displayName;
    }

    public Duration getDuration() {
        return duration;
    }

    void setDuration(Duration duration) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException("duration must be positive");
        }
        this.duration = duration;
    }

    public String getDurationLabel() {
        long hours = duration.toHours();
        long minutes = duration.minusHours(hours).toMinutes();
        return hours + " h " + minutes + " min";
    }
}
