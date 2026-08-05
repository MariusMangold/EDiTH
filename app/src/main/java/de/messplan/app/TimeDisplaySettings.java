package de.messplan.app;

import android.content.Context;

public final class TimeDisplaySettings {
    private static final String PREFS_NAME = "time_display_settings";
    private static final String KEY_USE_DAY_OFFSETS = "use_day_offsets";

    private TimeDisplaySettings() {
    }

    public static boolean useDayOffsets(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_USE_DAY_OFFSETS, true);
    }

    public static void setUseDayOffsets(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_USE_DAY_OFFSETS, enabled)
                .apply();
    }
}
