package de.messplan.app;

import android.content.Context;

public final class NotificationSettings {
    private static final String PREFS_NAME = "notification_settings";
    private static final String KEY_ENABLED = "notifications_enabled";

    private NotificationSettings() {
    }

    public static boolean isEnabled(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, true);
    }

    public static void setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ENABLED, enabled)
                .apply();
    }
}
