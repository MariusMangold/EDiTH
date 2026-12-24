package de.messplan.app;

import de.messplan.app.edithplus.EdithPlusActivity;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.DialogFragment;
import android.app.TimePickerDialog;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final String PREFS_NAME = "measurement_schedule";
    private static final String KEY_QUEUE = "queue";
    private static final String KEY_CALIBRATION_NAMES = "calibration_names";
    private static final String KEY_OPEN_OVERRIDES = "open_overrides";
    private static final String KEY_TURBO_OVERRIDES = "turbo_overrides";
    private static final String KEY_END_OVERRIDES = "end_overrides";
    private static final String KEY_START_EPOCH = "start_epoch";
    private static final String KEY_MANUAL_START = "manual_start";
    private static final String KEY_NOTIFICATION_PERMISSION_ASKED =
            "notification_permission_asked";
    private static final String KEY_EXACT_ALARM_PERMISSION_ASKED =
            "exact_alarm_permission_asked";
    private static final long NO_OPEN_OVERRIDE = Long.MIN_VALUE;
    private static final int NOTIFICATION_PERMISSION_REQUEST_CODE = 1201;
    private static final int LOAD_PLAN_REQUEST_CODE = 1401;
    private static final int EDITH_PLUS_REQUEST_CODE = 1501;
    private static final int MAX_PLAN_FILE_BYTES = 1_000_000;

    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);
    private static final DateTimeFormatter DATE_FORMAT =
            DateTimeFormatter.ofPattern("EEE, MMM dd, yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter FILE_NAME_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ENGLISH);
    private static final DateTimeFormatter SYNC_FORMAT =
            DateTimeFormatter.ofPattern("EEE, MMM dd, HH:mm", Locale.ENGLISH);

    private final List<MeasurementType> queue = new ArrayList<>();
    private final List<String> calibrationNames = new ArrayList<>();
    private final List<Long> openOverrides = new ArrayList<>();
    private final List<Long> turboOverrides = new ArrayList<>();
    private final List<Long> endOverrides = new ArrayList<>();
    private final Handler clockHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService syncExecutor = Executors.newSingleThreadExecutor();

    private SharedPreferences preferences;
    private ZonedDateTime startTime;
    private boolean manualStart;
    private boolean syncing;

    private TextView startTimeText;
    private TextView startDateText;
    private TextView startModeChip;
    private TextView countChip;
    private TextView emptyText;
    private LinearLayout queueRows;
    private Button clearButton;
    private Button setStartButton;
    private Button useNowButton;
    private Button addSmallButton;
    private Button addBigButton;
    private Button addSampleButton;
    private Button sharePlanButton;
    private Button uploadPlanButton;
    private Button downloadPlanButton;
    private TextView syncStatusText;
    private ImageView statusLogo;

    private final Runnable clockUpdater = new Runnable() {
        @Override
        public void run() {
            if (!manualStart && queue.isEmpty()) {
                startTime = currentDeviceMinute();
                renderSchedule();
            } else {
                updateStatusLogo();
            }
            clockHandler.postDelayed(this, 30_000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        DurationSettings.apply(this);
        setContentView(R.layout.activity_main);

        getWindow().setStatusBarColor(getColor(R.color.ink));
        getWindow().setNavigationBarColor(getColor(R.color.paper));
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

        bindViews();
        preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        NotificationScheduler.createChannel(this);
        loadState();
        configureActions();
        handleIncomingPlanIntent(getIntent());
    }

    @Override
    protected void onResume() {
        super.onResume();
        DurationSettings.apply(this);
        clockHandler.removeCallbacks(clockUpdater);
        clockHandler.post(clockUpdater);
        if (preferences != null && startTime != null) {
            renderSchedule();
        }
    }

    @Override
    protected void onPause() {
        clockHandler.removeCallbacks(clockUpdater);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        syncExecutor.shutdown(); // An upload that has started still finishes.
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingPlanIntent(intent);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == LOAD_PLAN_REQUEST_CODE
                && resultCode == RESULT_OK
                && data != null
                && data.getData() != null) {
            requestLoadPlan(data.getData());
        } else if (requestCode == EDITH_PLUS_REQUEST_CODE
                && resultCode == RESULT_OK
                && data != null
                && data.hasExtra(EdithPlusActivity.EXTRA_ESTIMATED_END)) {
            offerEstimatedEnd(
                    data.getLongExtra(EdithPlusActivity.EXTRA_ESTIMATED_END, 0L),
                    data.getLongExtra(EdithPlusActivity.EXTRA_OBSERVED_AT, 0L)
            );
        }
    }

    private void bindViews() {
        startTimeText = findViewById(R.id.startTimeText);
        startDateText = findViewById(R.id.startDateText);
        startModeChip = findViewById(R.id.startModeChip);
        countChip = findViewById(R.id.countChip);
        emptyText = findViewById(R.id.emptyText);
        queueRows = findViewById(R.id.queueRows);
        clearButton = findViewById(R.id.clearButton);
        setStartButton = findViewById(R.id.setStartButton);
        useNowButton = findViewById(R.id.useNowButton);
        addSmallButton = findViewById(R.id.addSmallButton);
        addBigButton = findViewById(R.id.addBigButton);
        addSampleButton = findViewById(R.id.addMeasurementButton);
        sharePlanButton = findViewById(R.id.sharePlanButton);
        uploadPlanButton = findViewById(R.id.uploadPlanButton);
        downloadPlanButton = findViewById(R.id.downloadPlanButton);
        syncStatusText = findViewById(R.id.syncStatusText);
        statusLogo = findViewById(R.id.statusLogo);
    }

    private void configureActions() {
        findViewById(R.id.edithPlusButton).setOnClickListener(view -> startActivityForResult(
                new Intent(this, EdithPlusActivity.class),
                EDITH_PLUS_REQUEST_CODE
        ));
        addSmallButton.setOnClickListener(
                view -> addMeasurement(MeasurementType.SMALL_CAL));
        addBigButton.setOnClickListener(
                view -> addMeasurement(MeasurementType.BIG_CAL));
        addSampleButton.setOnClickListener(
                view -> addMeasurement(MeasurementType.SAMPLE));
        setStartButton.setOnClickListener(view -> showStartTimePicker());
        useNowButton.setOnClickListener(view -> useCurrentDeviceTime());
        findViewById(R.id.loadPlanButton).setOnClickListener(view -> openPlanPicker());
        sharePlanButton.setOnClickListener(view -> sharePlan());
        uploadPlanButton.setOnClickListener(view ->
                uploadPlan(SyncSettings.load(this).version));
        downloadPlanButton.setOnClickListener(view -> downloadPlan());
        findViewById(R.id.settingsButton).setOnClickListener(view ->
                startActivity(new Intent(this, SettingsActivity.class)));
        clearButton.setOnClickListener(view -> confirmClearQueue());
    }

    private void addMeasurement(MeasurementType type) {
        if (queue.isEmpty() && !manualStart) {
            startTime = currentDeviceMinute();
        }
        queue.add(type);
        calibrationNames.add("");
        openOverrides.add(NO_OPEN_OVERRIDE);
        turboOverrides.add(NO_OPEN_OVERRIDE);
        endOverrides.add(NO_OPEN_OVERRIDE);
        saveState();
        renderSchedule();
        Toast.makeText(
                this,
                getString(R.string.entry_added, type.getDisplayName()),
                Toast.LENGTH_SHORT
        ).show();
    }

    private void showStartTimePicker() {
        TimePickerDialog dialog = new TimePickerDialog(
                this,
                (view, hourOfDay, minute) -> {
                    ZoneId zone = ZoneId.systemDefault();
                    startTime = LocalDate.now(zone)
                            .atTime(hourOfDay, minute)
                            .atZone(zone);
                    manualStart = true;
                    saveState();
                    renderSchedule();
                },
                startTime.getHour(),
                startTime.getMinute(),
                true
        );
        dialog.setTitle(R.string.set_start_time_title);
        dialog.setButton(
                DialogInterface.BUTTON_NEUTRAL,
                getString(R.string.now),
                (selectedDialog, which) -> useCurrentDeviceTime()
        );
        dialog.show();
    }

    private void showOpenTimePicker(int index, ZonedDateTime referenceOpen) {
        TimePickerDialog dialog = new TimePickerDialog(
                this,
                (view, hourOfDay, minute) -> {
                    ZonedDateTime actualOpen = closestTimeToReference(
                            referenceOpen,
                            hourOfDay,
                            minute
                    );
                    saveActualOpenTime(index, actualOpen);
                },
                referenceOpen.getHour(),
                referenceOpen.getMinute(),
                true
        );
        dialog.setTitle(R.string.set_actual_open);
        dialog.setButton(
                DialogInterface.BUTTON_NEUTRAL,
                getString(R.string.now),
                (selectedDialog, which) -> saveActualOpenTime(
                        index,
                        currentDeviceMinute()
                )
        );
        dialog.show();
    }

    private void saveActualOpenTime(int index, ZonedDateTime actualOpen) {
        openOverrides.set(index, actualOpen.toInstant().toEpochMilli());
        saveState();
        renderSchedule();
        Toast.makeText(
                this,
                R.string.actual_open_saved,
                Toast.LENGTH_SHORT
        ).show();
    }

    private void showTurboTimePicker(int index, ZonedDateTime referenceTurbo) {
        TimePickerDialog dialog = new TimePickerDialog(
                this,
                (view, hourOfDay, minute) -> {
                    ZonedDateTime actualTurbo = closestTimeToReference(
                            referenceTurbo,
                            hourOfDay,
                            minute
                    );
                    saveActualTurboTime(index, actualTurbo);
                },
                referenceTurbo.getHour(),
                referenceTurbo.getMinute(),
                true
        );
        dialog.setTitle(R.string.set_actual_turbo);
        dialog.setButton(
                DialogInterface.BUTTON_NEUTRAL,
                getString(R.string.now),
                (selectedDialog, which) -> saveActualTurboTime(
                        index,
                        currentDeviceMinute()
                )
        );
        dialog.show();
    }

    private void saveActualTurboTime(int index, ZonedDateTime actualTurbo) {
        turboOverrides.set(index, actualTurbo.toInstant().toEpochMilli());
        openOverrides.set(index, NO_OPEN_OVERRIDE);
        saveState();
        renderSchedule();
        Toast.makeText(
                this,
                R.string.actual_turbo_saved,
                Toast.LENGTH_SHORT
        ).show();
    }

    private void showEndTimePicker(int index, ZonedDateTime referenceEnd) {
        TimePickerDialog dialog = new TimePickerDialog(
                this,
                (view, hourOfDay, minute) -> {
                    ZonedDateTime actualEnd = closestTimeToReference(
                            referenceEnd,
                            hourOfDay,
                            minute
                    );
                    saveActualEndTime(index, actualEnd);
                },
                referenceEnd.getHour(),
                referenceEnd.getMinute(),
                true
        );
        dialog.setTitle(R.string.set_actual_end);
        dialog.setButton(
                DialogInterface.BUTTON_NEUTRAL,
                getString(R.string.now),
                (selectedDialog, which) -> saveActualEndTime(
                        index,
                        currentDeviceMinute()
                )
        );
        dialog.show();
    }

    private void saveActualEndTime(int index, ZonedDateTime actualEnd) {
        saveActualEndTime(index, actualEnd, R.string.actual_end_saved);
    }

    private void saveActualEndTime(int index, ZonedDateTime actualEnd, int savedMessage) {
        List<ScheduleCalculator.ScheduleEntry> entries = ScheduleCalculator.calculate(
                startTime,
                queue,
                actualOpenTimes(),
                actualTurboTimes(),
                actualEndTimes()
        );
        if (!actualEnd.isAfter(entries.get(index).getOpen())) {
            Toast.makeText(this, R.string.invalid_actual_end, Toast.LENGTH_LONG).show();
            return;
        }
        endOverrides.set(index, actualEnd.toInstant().toEpochMilli());
        saveState();
        renderSchedule();
        Toast.makeText(
                this,
                savedMessage,
                Toast.LENGTH_SHORT
        ).show();
    }

    /** Lets the user choose which queue entry ends at the time EDiTH+ estimated. */
    private void offerEstimatedEnd(long endEpochMillis, long observedEpochMillis) {
        if (queue.isEmpty()) {
            Toast.makeText(this, R.string.estimate_needs_queue, Toast.LENGTH_LONG).show();
            return;
        }
        ZonedDateTime estimatedEnd = Instant.ofEpochMilli(endEpochMillis)
                .atZone(ZoneId.systemDefault());
        List<ScheduleCalculator.ScheduleEntry> entries = ScheduleCalculator.calculate(
                startTime,
                queue,
                actualOpenTimes(),
                actualTurboTimes(),
                actualEndTimes()
        );
        String[] choices = new String[entries.size()];
        for (int index = 0; index < entries.size(); index++) {
            String customName = calibrationNames.get(index);
            choices[index] = getString(
                    R.string.estimate_entry_choice,
                    index + 1,
                    customName.isEmpty() ? queue.get(index).getDisplayName() : customName,
                    singleLine(formatMoment(entries.get(index).getEnd()))
            );
        }
        int[] chosen = {suggestedEntry(entries, observedEpochMillis)};
        new AlertDialog.Builder(this)
                .setTitle(getString(
                        R.string.estimate_target_title,
                        singleLine(formatMoment(estimatedEnd))
                ))
                .setSingleChoiceItems(choices, chosen[0], (dialog, which) -> chosen[0] = which)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.set_end_time, (dialog, which) -> saveActualEndTime(
                        chosen[0],
                        estimatedEnd,
                        R.string.estimated_end_saved
                ))
                .show();
    }

    /** The entry running when EDiTH+ observed the script, else the next one to end. */
    static int suggestedEntry(
            List<ScheduleCalculator.ScheduleEntry> entries,
            long observedEpochMillis
    ) {
        if (observedEpochMillis <= 0) {
            return 0;
        }
        Instant observed = Instant.ofEpochMilli(observedEpochMillis);
        for (int index = 0; index < entries.size(); index++) {
            ScheduleCalculator.ScheduleEntry entry = entries.get(index);
            if (!observed.isBefore(entry.getOpen().toInstant())
                    && observed.isBefore(entry.getEnd().toInstant())) {
                return index;
            }
        }
        for (int index = 0; index < entries.size(); index++) {
            if (entries.get(index).getEnd().toInstant().isAfter(observed)) {
                return index;
            }
        }
        return entries.size() - 1;
    }

    private static String singleLine(String moment) {
        return moment.replace('\n', ' ');
    }

    private ZonedDateTime closestTimeToReference(
            ZonedDateTime reference,
            int hour,
            int minute
    ) {
        ZonedDateTime candidate = reference.toLocalDate()
                .atTime(hour, minute)
                .atZone(reference.getZone());
        if (candidate.isBefore(reference.minusHours(12))) {
            return candidate.plusDays(1);
        }
        if (candidate.isAfter(reference.plusHours(12))) {
            return candidate.minusDays(1);
        }
        return candidate;
    }

    private void useCurrentDeviceTime() {
        startTime = currentDeviceMinute();
        manualStart = false;
        saveState();
        renderSchedule();
        Toast.makeText(this, R.string.device_time_applied, Toast.LENGTH_SHORT).show();
    }

    private void confirmClearQueue() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.clear_queue_title)
                .setMessage(R.string.clear_queue_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.clear, (dialog, which) -> {
                    queue.clear();
                    calibrationNames.clear();
                    openOverrides.clear();
                    turboOverrides.clear();
                    endOverrides.clear();
                    startTime = currentDeviceMinute();
                    manualStart = false;
                    saveState();
                    renderSchedule();
                })
                .show();
    }

    private void openPlanPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        startActivityForResult(intent, LOAD_PLAN_REQUEST_CODE);
    }

    private void sharePlan() {
        if (queue.isEmpty()) {
            return;
        }
        try {
            String fileName = "EDiTH-plan-"
                    + FILE_NAME_FORMAT.format(ZonedDateTime.now(ZoneId.systemDefault()))
                    + ScheduleFileCodec.FILE_EXTENSION;
            File directory = new File(getCacheDir(), "shared_plans");
            if (!directory.isDirectory() && !directory.mkdirs()) {
                throw new IOException("Cannot create shared plan directory");
            }
            File file = new File(directory, fileName);
            try (OutputStreamWriter writer = new OutputStreamWriter(
                    new FileOutputStream(file),
                    StandardCharsets.UTF_8
            )) {
                writer.write(ScheduleFileCodec.encode(currentPlanFile()));
            }

            Uri uri = new Uri.Builder()
                    .scheme(ContentResolver.SCHEME_CONTENT)
                    .authority(getPackageName() + ".planfiles")
                    .appendPath(fileName)
                    .build();
            Intent shareIntent = new Intent(Intent.ACTION_SEND)
                    .setType(ScheduleFileCodec.MIME_TYPE)
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            shareIntent.setClipData(ClipData.newUri(
                    getContentResolver(),
                    fileName,
                    uri
            ));
            startActivity(Intent.createChooser(
                    shareIntent,
                    getString(R.string.share_plan_chooser)
            ));
        } catch (IOException | IllegalArgumentException exception) {
            Toast.makeText(this, R.string.plan_share_failed, Toast.LENGTH_LONG).show();
        }
    }

    private ScheduleFileCodec.Plan currentPlanFile() {
        List<ScheduleFileCodec.Entry> entries = new ArrayList<>();
        for (int index = 0; index < queue.size(); index++) {
            Long openEpochMillis = openOverrides.get(index) == NO_OPEN_OVERRIDE
                    ? null
                    : openOverrides.get(index);
            Long turboEpochMillis = turboOverrides.get(index) == NO_OPEN_OVERRIDE
                    ? null
                    : turboOverrides.get(index);
            Long endEpochMillis = endOverrides.get(index) == NO_OPEN_OVERRIDE
                    ? null
                    : endOverrides.get(index);
            entries.add(new ScheduleFileCodec.Entry(
                    queue.get(index),
                    openEpochMillis,
                    turboEpochMillis,
                    endEpochMillis,
                    calibrationNames.get(index)
            ));
        }
        return new ScheduleFileCodec.Plan(
                startTime.toInstant().toEpochMilli(),
                manualStart,
                DurationSettings.getMinutes(this, MeasurementType.SMALL_CAL),
                DurationSettings.getMinutes(this, MeasurementType.BIG_CAL),
                DurationSettings.getMinutes(this, MeasurementType.SAMPLE),
                entries
        );
    }

    private void handleIncomingPlanIntent(Intent intent) {
        if (intent == null
                || !Intent.ACTION_VIEW.equals(intent.getAction())
                || intent.getData() == null) {
            return;
        }
        Uri uri = intent.getData();
        setIntent(new Intent());
        requestLoadPlan(uri);
    }

    private void requestLoadPlan(Uri uri) {
        if (queue.isEmpty()) {
            loadPlan(uri);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.replace_plan_title)
                .setMessage(R.string.replace_plan_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.replace, (dialog, which) -> loadPlan(uri))
                .show();
    }

    private void loadPlan(Uri uri) {
        try {
            applyPlan(ScheduleFileCodec.decode(readPlanText(uri)));
            Toast.makeText(this, R.string.plan_loaded, Toast.LENGTH_SHORT).show();
        } catch (IOException | IllegalArgumentException exception) {
            Toast.makeText(this, R.string.plan_load_failed, Toast.LENGTH_LONG).show();
        }
    }

    private void applyPlan(ScheduleFileCodec.Plan plan) {
        DurationSettings.saveMinutes(
                this,
                MeasurementType.SMALL_CAL,
                plan.getSmallCalMinutes()
        );
        DurationSettings.saveMinutes(
                this,
                MeasurementType.BIG_CAL,
                plan.getBigCalMinutes()
        );
        DurationSettings.saveMinutes(
                this,
                MeasurementType.SAMPLE,
                plan.getSampleMinutes()
        );
        DurationSettings.apply(this);

        CalibrationNameDialog editor = (CalibrationNameDialog) getFragmentManager()
                .findFragmentByTag(CalibrationNameDialog.TAG);
        if (editor != null) {
            editor.dismiss();
        }
        queue.clear();
        calibrationNames.clear();
        openOverrides.clear();
        turboOverrides.clear();
        endOverrides.clear();
        for (ScheduleFileCodec.Entry entry : plan.getEntries()) {
            queue.add(entry.getType());
            calibrationNames.add(entry.getCustomName());
            openOverrides.add(entry.getOpenEpochMillis() == null
                    ? NO_OPEN_OVERRIDE
                    : entry.getOpenEpochMillis());
            turboOverrides.add(entry.getTurboEpochMillis() == null
                    ? NO_OPEN_OVERRIDE
                    : entry.getTurboEpochMillis());
            endOverrides.add(entry.getEndEpochMillis() == null
                    ? NO_OPEN_OVERRIDE
                    : entry.getEndEpochMillis());
        }

        if (queue.isEmpty()) {
            startTime = currentDeviceMinute();
            manualStart = false;
        } else {
            startTime = Instant.ofEpochMilli(plan.getStartEpochMillis())
                    .atZone(ZoneId.systemDefault());
            manualStart = plan.isManualStart();
        }
        saveState();
        renderSchedule();
    }

    /** Uploads the plan unless somebody else has uploaded since the given server version. */
    private void uploadPlan(int baseVersion) {
        if (queue.isEmpty()) {
            return;
        }
        String plan;
        try {
            plan = ScheduleFileCodec.encode(currentPlanFile());
        } catch (IllegalArgumentException exception) {
            Toast.makeText(this, R.string.plan_share_failed, Toast.LENGTH_LONG).show();
            return;
        }
        SyncSettings settings = SyncSettings.load(this);
        sync(settings, () -> {
            try {
                SyncClient.RemotePlan uploaded = new SyncClient(settings).upload(plan, baseVersion);
                settings.saveVersion(this, uploaded);
                return () -> Toast.makeText(this, R.string.plan_uploaded, Toast.LENGTH_SHORT).show();
            } catch (SyncClient.ConflictException conflict) {
                return () -> confirmOverwrite(conflict.current);
            }
        });
    }

    private void confirmOverwrite(SyncClient.RemotePlan current) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.sync_conflict_title)
                .setMessage(getString(R.string.sync_conflict_message,
                        current.device, formatSyncTime(current.uploadedAt)))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.overwrite, (dialog, which) -> uploadPlan(current.version))
                .show();
    }

    private void downloadPlan() {
        SyncSettings settings = SyncSettings.load(this);
        sync(settings, () -> {
            SyncClient.RemotePlan remote = new SyncClient(settings).download();
            if (remote == null) {
                return () -> Toast.makeText(this, R.string.sync_no_plan, Toast.LENGTH_LONG).show();
            }
            ScheduleFileCodec.Plan plan;
            try {
                plan = ScheduleFileCodec.decode(remote.plan);
            } catch (IllegalArgumentException exception) {
                return () -> Toast.makeText(this, R.string.sync_invalid_plan, Toast.LENGTH_LONG).show();
            }
            return () -> confirmDownload(settings, remote, plan);
        });
    }

    private void confirmDownload(SyncSettings settings, SyncClient.RemotePlan remote,
                                 ScheduleFileCodec.Plan plan) {
        int count = plan.getEntries().size();
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.sync_download_title, remote.device))
                .setMessage(getString(R.string.sync_download_message,
                        formatSyncTime(remote.uploadedAt),
                        getResources().getQuantityString(R.plurals.measurement_count, count, count)))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.replace, (dialog, which) -> {
                    applyPlan(plan);
                    settings.saveVersion(this, remote);
                    renderSync();
                    Toast.makeText(this, R.string.plan_loaded, Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private interface SyncTask {
        /** Runs in the background and returns what to do with the result on the main thread. */
        Runnable run() throws IOException;
    }

    private void sync(SyncSettings settings, SyncTask task) {
        if (!settings.isConfigured()) {
            Toast.makeText(this, R.string.sync_not_configured, Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        if (syncing) {
            return;
        }
        syncing = true;
        renderSync();
        syncExecutor.execute(() -> {
            Runnable result;
            try {
                result = task.run();
            } catch (IOException exception) {
                int message = SyncClient.errorMessage(exception);
                result = () -> Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            }
            Runnable finish = result;
            clockHandler.post(() -> {
                if (isDestroyed()) {
                    return;
                }
                syncing = false;
                renderSync();
                finish.run();
            });
        });
    }

    private void renderSync() {
        boolean canUpload = !syncing && !queue.isEmpty();
        uploadPlanButton.setEnabled(canUpload);
        uploadPlanButton.setAlpha(canUpload ? 1.0f : 0.45f);
        downloadPlanButton.setEnabled(!syncing);
        downloadPlanButton.setAlpha(syncing ? 0.45f : 1.0f);

        SyncSettings settings = SyncSettings.load(this);
        if (syncing) {
            syncStatusText.setText(R.string.sync_running);
        } else if (!settings.isConfigured()) {
            syncStatusText.setText(R.string.sync_not_configured);
        } else if (settings.version == 0) {
            syncStatusText.setText(R.string.sync_never);
        } else {
            syncStatusText.setText(getString(
                    R.string.sync_last_version, formatSyncTime(settings.syncedAt)));
        }
    }

    private static String formatSyncTime(long epochMillis) {
        return SYNC_FORMAT.format(Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()));
    }

    private String readPlanText(Uri uri) throws IOException {
        try (InputStream inputStream = getContentResolver().openInputStream(uri);
             ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
            if (inputStream == null) {
                throw new IOException("Cannot open EDiTH plan");
            }
            byte[] buffer = new byte[8_192];
            int totalBytes = 0;
            int bytesRead;
            while ((bytesRead = inputStream.read(buffer)) != -1) {
                totalBytes += bytesRead;
                if (totalBytes > MAX_PLAN_FILE_BYTES) {
                    throw new IOException("EDiTH plan is too large");
                }
                outputStream.write(buffer, 0, bytesRead);
            }
            return outputStream.toString(StandardCharsets.UTF_8.name());
        }
    }

    private void renderSchedule() {
        updateDurationButtons();
        ZoneId deviceZone = ZoneId.systemDefault();
        if (!startTime.getZone().equals(deviceZone)) {
            startTime = startTime.withZoneSameInstant(deviceZone);
        }

        startTimeText.setText(TIME_FORMAT.format(startTime));
        startDateText.setText(DATE_FORMAT.format(startTime));
        startModeChip.setText(manualStart ? R.string.manual_time : R.string.device_time);

        int count = queue.size();
        countChip.setText(getResources().getQuantityString(
                R.plurals.measurement_count,
                count,
                count
        ));
        emptyText.setVisibility(count == 0 ? View.VISIBLE : View.GONE);
        clearButton.setVisibility(count == 0 ? View.GONE : View.VISIBLE);
        sharePlanButton.setEnabled(count > 0);
        sharePlanButton.setAlpha(count > 0 ? 1.0f : 0.45f);
        renderSync();

        boolean startTimeEditable = !hasActualEvent();
        setStartButton.setEnabled(startTimeEditable);
        setStartButton.setAlpha(startTimeEditable ? 1.0f : 0.45f);
        useNowButton.setEnabled(startTimeEditable);
        useNowButton.setAlpha(startTimeEditable ? 1.0f : 0.45f);

        List<ScheduleCalculator.ScheduleEntry> entries = ScheduleCalculator.calculate(
                startTime,
                queue,
                actualOpenTimes(),
                actualTurboTimes(),
                actualEndTimes()
        );

        queueRows.removeAllViews();
        for (int index = 0; index < entries.size(); index++) {
            queueRows.addView(createScheduleRow(entries.get(index), index));
            if (index < entries.size() - 1) {
                View divider = new View(this);
                divider.setBackgroundColor(getColor(R.color.line));
                queueRows.addView(divider, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(1)
                ));
            }
        }


        NotificationScheduler.reschedule(this, entries);
        LogoStateManager.reschedule(this, entries);
        updateStatusLogo();
        requestReminderPermissionsIfNeeded(entries);
    }

    private boolean hasActualEvent() {
        for (long openOverride : openOverrides) {
            if (openOverride != NO_OPEN_OVERRIDE) {
                return true;
            }
        }
        for (long turboOverride : turboOverrides) {
            if (turboOverride != NO_OPEN_OVERRIDE) {
                return true;
            }
        }
        for (long endOverride : endOverrides) {
            if (endOverride != NO_OPEN_OVERRIDE) {
                return true;
            }
        }
        return false;
    }

    private void updateDurationButtons() {
        addSmallButton.setText(getString(
                R.string.add_button_format,
                MeasurementType.SMALL_CAL.getDisplayName(),
                MeasurementType.SMALL_CAL.getDurationLabel()
        ));
        addBigButton.setText(getString(
                R.string.add_button_format,
                MeasurementType.BIG_CAL.getDisplayName(),
                MeasurementType.BIG_CAL.getDurationLabel()
        ));
        addSampleButton.setText(getString(
                R.string.add_button_format,
                MeasurementType.SAMPLE.getDisplayName(),
                MeasurementType.SAMPLE.getDurationLabel()
        ));
    }

    private void updateStatusLogo() {
        if (statusLogo != null) {
            statusLogo.setImageResource(LogoStateManager.drawableForCurrentState(this));
        }
    }

    void refreshStatusLogo() {
        updateStatusLogo();
    }

    private void requestReminderPermissionsIfNeeded(
            List<ScheduleCalculator.ScheduleEntry> entries
    ) {
        boolean hasSample = false;
        for (ScheduleCalculator.ScheduleEntry entry : entries) {
            if (entry.getType() == MeasurementType.SAMPLE) {
                hasSample = true;
                break;
            }
        }
        boolean notificationsEnabled = NotificationSettings.isEnabled(this);
        if (notificationsEnabled
                && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            if (!preferences.getBoolean(KEY_NOTIFICATION_PERMISSION_ASKED, false)) {
                preferences.edit()
                        .putBoolean(KEY_NOTIFICATION_PERMISSION_ASKED, true)
                        .apply();
                requestPermissions(
                        new String[]{Manifest.permission.POST_NOTIFICATIONS},
                        NOTIFICATION_PERMISSION_REQUEST_CODE
                );
            }
            return;
        }

        if (!hasSample) {
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AlarmManager alarmManager = getSystemService(AlarmManager.class);
            if (!alarmManager.canScheduleExactAlarms()
                    && !preferences.getBoolean(KEY_EXACT_ALARM_PERMISSION_ASKED, false)) {
                preferences.edit()
                        .putBoolean(KEY_EXACT_ALARM_PERMISSION_ASKED, true)
                        .apply();
                new AlertDialog.Builder(this)
                        .setTitle(R.string.exact_alarm_title)
                        .setMessage(R.string.exact_alarm_message)
                        .setNegativeButton(R.string.not_now, null)
                        .setPositiveButton(R.string.open_settings, (dialog, which) -> {
                            Intent intent = new Intent(
                                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                    Uri.parse("package:" + getPackageName())
                            );
                            startActivity(intent);
                        })
                        .show();
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode,
            String[] permissions,
            int[] grantResults
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == NOTIFICATION_PERMISSION_REQUEST_CODE) {
            renderSchedule();
        }
    }

    private List<ZonedDateTime> actualOpenTimes() {
        List<ZonedDateTime> times = new ArrayList<>();
        ZoneId zone = ZoneId.systemDefault();
        for (int index = 0; index < openOverrides.size(); index++) {
            Long epochMillis = openOverrides.get(index);
            times.add(queue.get(index) != MeasurementType.SAMPLE
                    || epochMillis == NO_OPEN_OVERRIDE
                    ? null
                    : Instant.ofEpochMilli(epochMillis).atZone(zone));
        }
        return times;
    }

    private List<ZonedDateTime> actualTurboTimes() {
        List<ZonedDateTime> times = new ArrayList<>();
        ZoneId zone = ZoneId.systemDefault();
        for (int index = 0; index < turboOverrides.size(); index++) {
            Long epochMillis = turboOverrides.get(index);
            times.add(queue.get(index) != MeasurementType.SAMPLE
                    || epochMillis == NO_OPEN_OVERRIDE
                    ? null
                    : Instant.ofEpochMilli(epochMillis).atZone(zone));
        }
        return times;
    }

    private List<ZonedDateTime> actualEndTimes() {
        List<ZonedDateTime> times = new ArrayList<>();
        ZoneId zone = ZoneId.systemDefault();
        for (long epochMillis : endOverrides) {
            times.add(epochMillis == NO_OPEN_OVERRIDE
                    ? null
                    : Instant.ofEpochMilli(epochMillis).atZone(zone));
        }
        return times;
    }

    private View createScheduleRow(ScheduleCalculator.ScheduleEntry entry, int index) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(11), dp(2), dp(11));

        LinearLayout typeArea = new LinearLayout(this);
        typeArea.setOrientation(LinearLayout.VERTICAL);
        String typeName = entry.getType().getDisplayName();
        String customName = calibrationNames.get(index);
        String displayName = customName.isEmpty() ? typeName : customName;
        boolean canRename = entry.getType() != MeasurementType.SAMPLE;
        TextView typeText = textView(displayName, 13, canRename ? R.color.teal_dark : R.color.ink);
        typeText.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        typeText.setMaxLines(2);
        typeText.setEllipsize(TextUtils.TruncateAt.END);
        typeArea.addView(typeText);
        String duration = entry.getType().getDurationLabel();
        String detail = customName.isEmpty() ? duration : getString(R.string.calibration_detail, typeName, duration);
        TextView durationText = textView(detail, 10, R.color.muted);
        durationText.setPadding(0, dp(2), 0, 0);
        typeArea.addView(durationText);
        if (canRename) {
            typeArea.setGravity(Gravity.CENTER_VERTICAL);
            typeArea.setMinimumHeight(dp(48));
            TypedValue background = new TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, background, true);
            typeArea.setBackgroundResource(background.resourceId);
            typeArea.setContentDescription(getString(R.string.rename_entry_description, displayName, detail));
            typeArea.setFocusable(true);
            typeArea.setOnClickListener(view -> showCalibrationNameEditor(index));
        }
        row.addView(typeArea, weightedParams(1.15f));

        String turboValue = entry.getTurboSwitch() == null
                ? getString(R.string.not_available)
                : formatMoment(entry.getTurboSwitch());
        int turboColor = entry.getTurboSwitch() == null
                ? R.color.muted
                : entry.hasActualTurbo() ? R.color.amber : R.color.teal_dark;
        boolean turboEditable = entry.getType() == MeasurementType.SAMPLE;
        ZonedDateTime turboReference = entry.getTurboSwitch() == null
                ? currentDeviceMinute()
                : entry.getTurboSwitch();
        row.addView(createTableCell(
                turboValue,
                turboColor,
                0.9f,
                turboEditable,
                turboEditable
                        ? view -> showTurboTimePicker(index, turboReference)
                        : null
        ));

        if (entry.getType() == MeasurementType.SAMPLE) {
            String openValue = formatMoment(entry.getOpen());
            row.addView(createTableCell(
                    openValue,
                    entry.hasActualOpen() ? R.color.amber : R.color.teal_dark,
                    0.82f,
                    true,
                    view -> showOpenTimePicker(index, entry.getOpen())
            ));
        } else {
            row.addView(createTableCell(
                    getString(R.string.not_available),
                    R.color.muted,
                    0.82f,
                    false,
                    null
            ));
        }

        row.addView(createTableCell(
                formatMoment(entry.getEnd()),
                entry.hasActualEnd() ? R.color.amber : R.color.ink,
                0.82f,
                true,
                view -> showEndTimePicker(index, entry.getEnd())
        ));

        TextView menuButton = textView("\u22EE", 22, R.color.muted);
        menuButton.setGravity(Gravity.CENTER);
        menuButton.setContentDescription(getString(
                R.string.entry_actions,
                displayName
        ));
        menuButton.setClickable(true);
        menuButton.setFocusable(true);
        menuButton.setBackgroundTintList(ColorStateList.valueOf(Color.TRANSPARENT));
        menuButton.setOnClickListener(view -> showRowMenu(view, index));
        row.addView(menuButton, new LinearLayout.LayoutParams(dp(32), dp(48)));

        return row;
    }

    private View createTableCell(
            String value,
            int valueColor,
            float weight,
            boolean highlighted,
            View.OnClickListener listener
    ) {
        TextView valueView = textView(value, 13, valueColor);
        valueView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        valueView.setGravity(Gravity.CENTER);
        valueView.setMaxLines(2);
        valueView.setPadding(dp(3), dp(7), dp(3), dp(7));
        if (highlighted) {
            valueView.setBackgroundResource(R.drawable.chip_background);
        }
        if (listener != null) {
            valueView.setClickable(true);
            valueView.setFocusable(true);
            valueView.setOnClickListener(listener);
        }
        valueView.setLayoutParams(weightedParams(weight));
        return valueView;
    }

    private LinearLayout.LayoutParams weightedParams(float weight) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
    }

    private void showCalibrationNameEditor(int index) {
        CalibrationNameDialog dialog = new CalibrationNameDialog();
        Bundle arguments = new Bundle();
        arguments.putInt("index", index);
        dialog.setArguments(arguments);
        dialog.show(getFragmentManager(), CalibrationNameDialog.TAG);
    }

    public static class CalibrationNameDialog extends DialogFragment {
        private static final String TAG = "calibrationName";

        @Override
        public Dialog onCreateDialog(Bundle savedInstanceState) {
            MainActivity planner = (MainActivity) getActivity();
            int index = getArguments().getInt("index");
            View fields = planner.getLayoutInflater().inflate(R.layout.calibration_name_editor, null);
            EditText input = fields.findViewById(R.id.calibrationName);
            input.setFilters(new InputFilter[] { new InputFilter.LengthFilter(ScheduleFileCodec.MAX_NAME_LENGTH) });
            input.setHint(planner.queue.get(index).getDisplayName());
            input.setText(planner.calibrationNames.get(index));
            input.selectAll();
            AlertDialog dialog = new AlertDialog.Builder(planner)
                    .setTitle(R.string.rename_calibration)
                    .setView(fields)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.save_name, (ignored, which) -> {
                        String name = ScheduleFileCodec.Entry.normalizeName(input.getText().toString());
                        planner.calibrationNames.set(index, name);
                        planner.saveState();
                        planner.renderSchedule();
                    }).create();
            input.requestFocus();
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
            return dialog;
        }
    }

    private void showRowMenu(View anchor, int index) {
        PopupMenu popup = new PopupMenu(this, anchor);
        Menu menu = popup.getMenu();
        menu.add(0, 1, 0, R.string.move_up).setEnabled(index > 0);
        menu.add(0, 2, 1, R.string.move_down).setEnabled(index < queue.size() - 1);
        menu.add(0, 3, 2, R.string.reset_turbo)
                .setEnabled(queue.get(index) == MeasurementType.SAMPLE
                        && turboOverrides.get(index) != NO_OPEN_OVERRIDE);
        menu.add(0, 4, 3, R.string.reset_open)
                .setEnabled(queue.get(index) == MeasurementType.SAMPLE
                        && openOverrides.get(index) != NO_OPEN_OVERRIDE);
        menu.add(0, 5, 4, R.string.reset_end)
                .setEnabled(endOverrides.get(index) != NO_OPEN_OVERRIDE);
        menu.add(0, 6, 5, R.string.remove);
        if (queue.get(index) != MeasurementType.SAMPLE) {
            menu.add(0, 7, 0, R.string.rename_calibration);
        }
        popup.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 7) {
                showCalibrationNameEditor(index);
                return true;
            } else if (item.getItemId() == 1 && index > 0) {
                Collections.swap(queue, index, index - 1);
                Collections.swap(calibrationNames, index, index - 1);
                Collections.swap(openOverrides, index, index - 1);
                Collections.swap(turboOverrides, index, index - 1);
                Collections.swap(endOverrides, index, index - 1);
            } else if (item.getItemId() == 2 && index < queue.size() - 1) {
                Collections.swap(queue, index, index + 1);
                Collections.swap(calibrationNames, index, index + 1);
                Collections.swap(openOverrides, index, index + 1);
                Collections.swap(turboOverrides, index, index + 1);
                Collections.swap(endOverrides, index, index + 1);
            } else if (item.getItemId() == 3) {
                turboOverrides.set(index, NO_OPEN_OVERRIDE);
            } else if (item.getItemId() == 4) {
                openOverrides.set(index, NO_OPEN_OVERRIDE);
            } else if (item.getItemId() == 5) {
                endOverrides.set(index, NO_OPEN_OVERRIDE);
            } else if (item.getItemId() == 6) {
                queue.remove(index);
                calibrationNames.remove(index);
                openOverrides.remove(index);
                turboOverrides.remove(index);
                endOverrides.remove(index);
                if (queue.isEmpty()) {
                    startTime = currentDeviceMinute();
                    manualStart = false;
                }
            } else {
                return false;
            }
            saveState();
            renderSchedule();
            return true;
        });
        popup.show();
    }

    private String formatMoment(ZonedDateTime moment) {
        return ScheduleTimeFormatter.format(
                startTime,
                moment,
                TimeDisplaySettings.useDayOffsets(this)
        );
    }


    private TextView textView(String text, int sizeSp, int colorResource) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(sizeSp);
        view.setTextColor(getColor(colorResource));
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private ZonedDateTime currentDeviceMinute() {
        return ZonedDateTime.now(ZoneId.systemDefault()).withSecond(0).withNano(0);
    }

    private void saveState() {
        StringBuilder serializedQueue = new StringBuilder();
        StringBuilder serializedOpenOverrides = new StringBuilder();
        StringBuilder serializedTurboOverrides = new StringBuilder();
        StringBuilder serializedEndOverrides = new StringBuilder();
        for (int index = 0; index < queue.size(); index++) {
            if (index > 0) {
                serializedQueue.append(',');
                serializedOpenOverrides.append(',');
                serializedTurboOverrides.append(',');
                serializedEndOverrides.append(',');
            }
            serializedQueue.append(queue.get(index).name());
            long openOverride = openOverrides.get(index);
            if (openOverride != NO_OPEN_OVERRIDE) {
                serializedOpenOverrides.append(openOverride);
            }
            long turboOverride = turboOverrides.get(index);
            if (turboOverride != NO_OPEN_OVERRIDE) {
                serializedTurboOverrides.append(turboOverride);
            }
            long endOverride = endOverrides.get(index);
            if (endOverride != NO_OPEN_OVERRIDE) {
                serializedEndOverrides.append(endOverride);
            }
        }

        preferences.edit()
                .putString(KEY_QUEUE, serializedQueue.toString())
                .putString(KEY_CALIBRATION_NAMES, String.join("\n", calibrationNames))
                .putString(KEY_OPEN_OVERRIDES, serializedOpenOverrides.toString())
                .putString(KEY_TURBO_OVERRIDES, serializedTurboOverrides.toString())
                .putString(KEY_END_OVERRIDES, serializedEndOverrides.toString())
                .putLong(KEY_START_EPOCH, startTime.toInstant().toEpochMilli())
                .putBoolean(KEY_MANUAL_START, manualStart)
                .apply();
    }

    private void loadState() {
        manualStart = preferences.getBoolean(KEY_MANUAL_START, false);
        if (preferences.contains(KEY_START_EPOCH)) {
            startTime = Instant.ofEpochMilli(
                    preferences.getLong(KEY_START_EPOCH, 0L)
            ).atZone(ZoneId.systemDefault());
        } else {
            startTime = currentDeviceMinute();
        }

        String serializedQueue = preferences.getString(KEY_QUEUE, "");
        String[] names = preferences.getString(KEY_CALIBRATION_NAMES, "").split("\n", -1);
        String serializedOpenOverrides = preferences.getString(KEY_OPEN_OVERRIDES, "");
        String serializedTurboOverrides = preferences.getString(KEY_TURBO_OVERRIDES, "");
        String serializedEndOverrides = preferences.getString(KEY_END_OVERRIDES, "");
        String[] openOverrideValues = serializedOpenOverrides == null
                ? new String[0]
                : serializedOpenOverrides.split(",", -1);
        String[] turboOverrideValues = serializedTurboOverrides == null
                ? new String[0]
                : serializedTurboOverrides.split(",", -1);
        String[] endOverrideValues = serializedEndOverrides == null
                ? new String[0]
                : serializedEndOverrides.split(",", -1);

        if (serializedQueue != null && !serializedQueue.trim().isEmpty()) {
            String[] queueValues = serializedQueue.split(",");
            for (int index = 0; index < queueValues.length; index++) {
                MeasurementType type = parseMeasurementType(queueValues[index]);
                if (type == null) {
                    continue;
                }
                queue.add(type);
                calibrationNames.add(type != MeasurementType.SAMPLE && index < names.length ? names[index] : "");
                openOverrides.add(type == MeasurementType.SAMPLE
                        ? parseOverride(openOverrideValues, index)
                        : NO_OPEN_OVERRIDE);
                turboOverrides.add(type == MeasurementType.SAMPLE
                        ? parseOverride(turboOverrideValues, index)
                        : NO_OPEN_OVERRIDE);
                endOverrides.add(parseOverride(endOverrideValues, index));
            }
        }

        while (openOverrides.size() < queue.size()) {
            openOverrides.add(NO_OPEN_OVERRIDE);
        }
        while (turboOverrides.size() < queue.size()) {
            turboOverrides.add(NO_OPEN_OVERRIDE);
        }
        while (endOverrides.size() < queue.size()) {
            endOverrides.add(NO_OPEN_OVERRIDE);
        }
        if (queue.isEmpty()) {
            startTime = currentDeviceMinute();
            manualStart = false;
            saveState();
        }
    }

    private MeasurementType parseMeasurementType(String value) {
        if ("MEASUREMENT".equals(value)) {
            return MeasurementType.SAMPLE;
        }
        if ("SMALL_CALL".equals(value)) {
            return MeasurementType.SMALL_CAL;
        }
        if ("BIG_CALL".equals(value)) {
            return MeasurementType.BIG_CAL;
        }
        try {
            return MeasurementType.valueOf(value);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private long parseOverride(String[] overrideValues, int index) {
        if (index >= overrideValues.length || overrideValues[index].isEmpty()) {
            return NO_OPEN_OVERRIDE;
        }
        try {
            return Long.parseLong(overrideValues[index]);
        } catch (NumberFormatException ignored) {
            return NO_OPEN_OVERRIDE;
        }
    }
}
