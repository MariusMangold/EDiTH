package de.messplan.app;

import java.time.Duration;

public enum MeasurementType {
    SMALL_CAL("Small cal", Duration.ofHours(4).plusMinutes(45)),
    BIG_CAL("Big cal", Duration.ofHours(4).plusMinutes(45)),
    SAMPLE("Sample", Duration.ofHours(4).plusMinutes(5));

    private final String displayName;
    private Duration duration;

    MeasurementType(String displayName, Duration duration) {
        this.displayName = displayName;
        this.duration = duration;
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
