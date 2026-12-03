package de.messplan.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.time.Duration;

public final class DurationSettings {
    private static final String PREFS_NAME = "duration_settings";

    private DurationSettings() {
    }

    public static void apply(Context context) {
        for (MeasurementType type : MeasurementType.values()) {
            type.setDuration(Duration.ofMinutes(getMinutes(context, type)));
        }
    }

    public static int getMinutes(Context context, MeasurementType type) {
        return preferences(context).getInt(key(type), type.getDefaultMinutes());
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
}
