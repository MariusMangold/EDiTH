package de.messplan.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

public final class LogoStateManager {
    public static final String EXTRA_STATE = "logo_state";

    static final int STATE_BLACK = 0;
    static final int STATE_ORANGE = 1;
    static final int STATE_RED = 2;

    private static final String PREFS_NAME = "logo_state_schedule";
    private static final String KEY_CURRENT_STATE = "current_state";
    private static final String KEY_DISPLAY_STATE = "display_state";
    private static final String KEY_DEFERRED_STATE = "deferred_state";
    private static final String KEY_REQUEST_CODES = "request_codes";
    private static final int REQUEST_CODE_BASE = 9_000;
    private static final long ORANGE_LEAD_MILLIS = 20L * 60L * 1_000L;

    private LogoStateManager() {
    }

    public static void reschedule(
            Context context,
            List<ScheduleCalculator.ScheduleEntry> entries
    ) {
        AlarmManager alarmManager = context.getSystemService(AlarmManager.class);
        cancelPrevious(context, alarmManager);

        long now = System.currentTimeMillis();
        int requiredState = STATE_BLACK;
        int requestCode = REQUEST_CODE_BASE;
        List<Integer> requestCodes = new ArrayList<>();

        for (ScheduleCalculator.ScheduleEntry entry : entries) {
            if (entry.getType() != MeasurementType.SAMPLE) {
                continue;
            }
            if (entry.getTurboSwitch() != null && !entry.hasActualTurbo()) {
                requiredState = Math.max(requiredState, stateAt(now, entry.getTurboSwitch()));
                requestCode = scheduleTransitions(
                        context,
                        alarmManager,
                        entry.getTurboSwitch(),
                        requestCode,
                        requestCodes,
                        now
                );
            }
            if (!entry.hasActualOpen()) {
                requiredState = Math.max(requiredState, stateAt(now, entry.getOpen()));
                requestCode = scheduleTransitions(
                        context,
                        alarmManager,
                        entry.getOpen(),
                        requestCode,
                        requestCodes,
                        now
                );
            }
        }

        saveRequestCodes(context, requestCodes);
        applyState(context, requiredState, true);
    }

    public static int drawableForCurrentState(Context context) {
        switch (displayState(context)) {
            case STATE_ORANGE:
                return R.drawable.ic_logo_orange;
            case STATE_RED:
                return R.drawable.ic_logo_red;
            case STATE_BLACK:
            default:
                return R.drawable.ic_logo_black;
        }
    }

    static void applyState(Context context, int requestedState, boolean allowDowngrade) {
        if (requestedState < STATE_BLACK || requestedState > STATE_RED) {
            return;
        }

        int displayState = displayState(context);
        if (!allowDowngrade && requestedState < displayState) {
            return;
        }

        if (requestedState != displayState) {
            preferences(context).edit()
                    .putInt(KEY_DISPLAY_STATE, requestedState)
                    .apply();
            EDiTHApplication.notifyStatusLogoChanged(context);
        }

        if (EDiTHApplication.isAppOpen(context)) {
            deferState(context, requestedState, allowDowngrade);
            return;
        }
        int currentState = currentState(context);
        if (requestedState == currentState) {
            return;
        }

        PackageManager packageManager = context.getPackageManager();
        String packageName = context.getPackageName();
        ComponentName black = new ComponentName(packageName, packageName + ".EDiTHBlackIcon");
        ComponentName orange = new ComponentName(packageName, packageName + ".EDiTHOrangeIcon");
        ComponentName red = new ComponentName(packageName, packageName + ".EDiTHRedIcon");
        ComponentName selected = requestedState == STATE_RED
                ? red
                : requestedState == STATE_ORANGE ? orange : black;

        packageManager.setComponentEnabledSetting(
                selected,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
        );
        setDisabledUnlessSelected(packageManager, black, selected);
        setDisabledUnlessSelected(packageManager, orange, selected);
        setDisabledUnlessSelected(packageManager, red, selected);

        preferences(context).edit().putInt(KEY_CURRENT_STATE, requestedState).apply();
    }

    static void applyDeferredState(Context context) {
        SharedPreferences preferences = preferences(context);
        int deferredState = preferences.getInt(KEY_DEFERRED_STATE, -1);
        if (deferredState < STATE_BLACK || deferredState > STATE_RED) {
            return;
        }
        preferences.edit().remove(KEY_DEFERRED_STATE).apply();
        applyState(context, deferredState, true);
    }

    private static int currentState(Context context) {
        return preferences(context).getInt(KEY_CURRENT_STATE, STATE_BLACK);
    }

    private static int displayState(Context context) {
        SharedPreferences preferences = preferences(context);
        return preferences.getInt(
                KEY_DISPLAY_STATE,
                preferences.getInt(KEY_CURRENT_STATE, STATE_BLACK)
        );
    }

    private static void deferState(
            Context context,
            int requestedState,
            boolean allowDowngrade
    ) {
        SharedPreferences preferences = preferences(context);
        int deferredState = preferences.getInt(KEY_DEFERRED_STATE, STATE_BLACK);
        int stateToSave = allowDowngrade
                ? requestedState
                : Math.max(deferredState, requestedState);
        preferences.edit().putInt(KEY_DEFERRED_STATE, stateToSave).apply();
    }

    private static int stateAt(long now, ZonedDateTime eventTime) {
        long eventMillis = eventTime.toInstant().toEpochMilli();
        if (eventMillis <= now) {
            return STATE_RED;
        }
        if (eventMillis - ORANGE_LEAD_MILLIS <= now) {
            return STATE_ORANGE;
        }
        return STATE_BLACK;
    }

    private static int scheduleTransitions(
            Context context,
            AlarmManager alarmManager,
            ZonedDateTime eventTime,
            int firstRequestCode,
            List<Integer> requestCodes,
            long now
    ) {
        long eventMillis = eventTime.toInstant().toEpochMilli();
        long orangeMillis = eventMillis - ORANGE_LEAD_MILLIS;
        int nextRequestCode = firstRequestCode;

        if (orangeMillis > now) {
            scheduleState(
                    context,
                    alarmManager,
                    nextRequestCode,
                    orangeMillis,
                    STATE_ORANGE
            );
            requestCodes.add(nextRequestCode++);
        }
        if (eventMillis > now) {
            scheduleState(
                    context,
                    alarmManager,
                    nextRequestCode,
                    eventMillis,
                    STATE_RED
            );
            requestCodes.add(nextRequestCode++);
        }
        return nextRequestCode;
    }

    private static void scheduleState(
            Context context,
            AlarmManager alarmManager,
            int requestCode,
            long triggerAtMillis,
            int state
    ) {
        PendingIntent pendingIntent = pendingIntent(
                context,
                requestCode,
                PendingIntent.FLAG_UPDATE_CURRENT,
                state
        );
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                || alarmManager.canScheduleExactAlarms()) {
            try {
                alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                );
                return;
            } catch (SecurityException ignored) {
                // Fall back to an inexact alarm if exact alarms are not available.
            }
        }
        alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis,
                pendingIntent
        );
    }

    private static void cancelPrevious(Context context, AlarmManager alarmManager) {
        String serialized = preferences(context).getString(KEY_REQUEST_CODES, "");
        if (serialized == null || serialized.isEmpty()) {
            return;
        }
        for (String value : serialized.split(",")) {
            try {
                int requestCode = Integer.parseInt(value);
                PendingIntent pendingIntent = pendingIntent(
                        context,
                        requestCode,
                        PendingIntent.FLAG_NO_CREATE,
                        STATE_BLACK
                );
                if (pendingIntent != null) {
                    alarmManager.cancel(pendingIntent);
                    pendingIntent.cancel();
                }
            } catch (NumberFormatException ignored) {
                // Ignore a corrupted saved request code.
            }
        }
    }

    private static PendingIntent pendingIntent(
            Context context,
            int requestCode,
            int creationFlag,
            int state
    ) {
        Intent intent = new Intent(context, LogoStateReceiver.class)
                .setAction("de.messplan.app.LOGO_STATE_" + requestCode)
                .putExtra(EXTRA_STATE, state);
        return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                creationFlag | PendingIntent.FLAG_IMMUTABLE
        );
    }

    private static void setDisabledUnlessSelected(
            PackageManager packageManager,
            ComponentName component,
            ComponentName selected
    ) {
        if (!component.equals(selected)) {
            packageManager.setComponentEnabledSetting(
                    component,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
            );
        }
    }

    private static void saveRequestCodes(Context context, List<Integer> requestCodes) {
        StringBuilder serialized = new StringBuilder();
        for (Integer requestCode : requestCodes) {
            if (serialized.length() > 0) {
                serialized.append(',');
            }
            serialized.append(requestCode);
        }
        preferences(context).edit()
                .putString(KEY_REQUEST_CODES, serialized.toString())
                .apply();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }
}
