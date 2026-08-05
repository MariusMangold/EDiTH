package de.messplan.app;

import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class NotificationScheduler {
    public static final String CHANNEL_ID = "edith_measurement_reminders";
    public static final String EXTRA_NOTIFICATION_ID = "notification_id";
    public static final String EXTRA_TITLE = "notification_title";
    public static final String EXTRA_MESSAGE = "notification_message";

    private static final String PREFS_NAME = "notification_schedule";
    private static final String KEY_REQUEST_CODES = "request_codes";
    private static final int REQUEST_CODE_BASE = 4_000;
    private static final long FIVE_MINUTES_MILLIS = 5L * 60L * 1_000L;
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);

    private NotificationScheduler() {
    }

    public static void createChannel(Context context) {
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_HIGH
        );
        channel.setDescription(context.getString(
                R.string.notification_channel_description));
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(channel);
    }

    public static void reschedule(
            Context context,
            List<ScheduleCalculator.ScheduleEntry> entries
    ) {
        AlarmManager alarmManager = context.getSystemService(AlarmManager.class);
        cancelPrevious(context, alarmManager);
        if (!NotificationSettings.isEnabled(context)) {
            saveRequestCodes(context, new ArrayList<>());
            return;
        }
        createChannel(context);

        List<Integer> requestCodes = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (int index = 0; index < entries.size(); index++) {
            ScheduleCalculator.ScheduleEntry entry = entries.get(index);
            if (entry.getType() != MeasurementType.SAMPLE) {
                continue;
            }

            if (entry.getTurboSwitch() != null && !entry.hasActualTurbo()) {
                int turboRequestCode = REQUEST_CODE_BASE + index * 2;
                scheduleReminder(
                        context,
                        alarmManager,
                        turboRequestCode,
                        entry.getTurboSwitch(),
                        R.string.turbo_reminder_title,
                        R.string.turbo_reminder_text,
                        now
                );
                if (entry.getTurboSwitch().toInstant().toEpochMilli()
                        - FIVE_MINUTES_MILLIS > now) {
                    requestCodes.add(turboRequestCode);
                }
            }

            if (!entry.hasActualOpen()) {
                int openRequestCode = REQUEST_CODE_BASE + index * 2 + 1;
                scheduleReminder(
                        context,
                        alarmManager,
                        openRequestCode,
                        entry.getOpen(),
                        R.string.sample_open_reminder_title,
                        R.string.sample_open_reminder_text,
                        now
                );
                if (entry.getOpen().toInstant().toEpochMilli()
                        - FIVE_MINUTES_MILLIS > now) {
                    requestCodes.add(openRequestCode);
                }
            }
        }
        saveRequestCodes(context, requestCodes);
    }

    public static void cancelAll(Context context) {
        AlarmManager alarmManager = context.getSystemService(AlarmManager.class);
        cancelPrevious(context, alarmManager);
        saveRequestCodes(context, new ArrayList<>());
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.cancelAll();
    }

    private static void scheduleReminder(
            Context context,
            AlarmManager alarmManager,
            int requestCode,
            ZonedDateTime eventTime,
            int titleResource,
            int messageResource,
            long now
    ) {
        long triggerAtMillis = eventTime.toInstant().toEpochMilli() - FIVE_MINUTES_MILLIS;
        if (triggerAtMillis <= now) {
            return;
        }

        String formattedTime = TIME_FORMAT.format(eventTime);
        Intent intent = new Intent(context, ReminderReceiver.class)
                .putExtra(EXTRA_NOTIFICATION_ID, requestCode)
                .putExtra(EXTRA_TITLE, context.getString(titleResource))
                .putExtra(EXTRA_MESSAGE, context.getString(messageResource, formattedTime));
        PendingIntent pendingIntent = PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                || alarmManager.canScheduleExactAlarms()) {
            try {
                alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                );
            } catch (SecurityException ignored) {
                alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                );
            }
        } else {
            alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
            );
        }
    }

    private static void cancelPrevious(Context context, AlarmManager alarmManager) {
        String serialized = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_REQUEST_CODES, "");
        if (serialized == null || serialized.isEmpty()) {
            return;
        }
        for (String value : serialized.split(",")) {
            try {
                int requestCode = Integer.parseInt(value);
                Intent intent = new Intent(context, ReminderReceiver.class);
                PendingIntent pendingIntent = PendingIntent.getBroadcast(
                        context,
                        requestCode,
                        intent,
                        PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE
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

    private static void saveRequestCodes(Context context, List<Integer> requestCodes) {
        StringBuilder serialized = new StringBuilder();
        for (Integer requestCode : requestCodes) {
            if (serialized.length() > 0) {
                serialized.append(',');
            }
            serialized.append(requestCode);
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_REQUEST_CODES, serialized.toString())
                .apply();
    }
}
