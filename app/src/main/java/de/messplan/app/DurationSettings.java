package de.messplan.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.time.Duration;

public final class DurationSettings {
    private static final String PREFS_NAME = "duration_settings";
    private static final int DEFAULT_SMALL_CAL_MINUTES = 4 * 60 + 45;
    private static final int DEFAULT_BIG_CAL_MINUTES = 4 * 60 + 45;
    private static final int DEFAULT_SAMPLE_MINUTES = 4 * 60 + 5;

    private DurationSettings() {
    }

    public static void apply(Context context) {
        MeasurementType.SMALL_CAL.setDuration(Duration.ofMinutes(
                getMinutes(context, MeasurementType.SMALL_CAL)));
        MeasurementType.BIG_CAL.setDuration(Duration.ofMinutes(
                getMinutes(context, MeasurementType.BIG_CAL)));
        MeasurementType.SAMPLE.setDuration(Duration.ofMinutes(
                getMinutes(context, MeasurementType.SAMPLE)));
    }

    public static int getMinutes(Context context, MeasurementType type) {
        return preferences(context).getInt(key(type), defaultMinutes(type));
    }

    public static void saveMinutes(Context context, MeasurementType type, int minutes) {
        if (minutes <= 0) {
            throw new IllegalArgumentException("minutes must be positive");
        }
        preferences(context).edit().putInt(key(type), minutes).apply();
    }

    public static void reset(Context context) {
        preferences(context).edit().clear().apply();
        apply(context);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static String key(MeasurementType type) {
        return "duration_" + type.name().toLowerCase();
    }

    private static int defaultMinutes(MeasurementType type) {
        switch (type) {
            case SMALL_CAL:
                return DEFAULT_SMALL_CAL_MINUTES;
            case BIG_CAL:
                return DEFAULT_BIG_CAL_MINUTES;
            case SAMPLE:
                return DEFAULT_SAMPLE_MINUTES;
            default:
                throw new IllegalArgumentException("Unknown measurement type: " + type);
        }
    }
}
