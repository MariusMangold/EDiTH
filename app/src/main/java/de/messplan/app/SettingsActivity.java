package de.messplan.app;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;

public class SettingsActivity extends Activity {
    private EditText smallCalHours;
    private EditText smallCalMinutes;
    private EditText bigCalHours;
    private EditText bigCalMinutes;
    private EditText sampleHours;
    private EditText sampleMinutes;
    private Switch notificationSwitch;
    private Switch dayOffsetSwitch;
    private EditText syncServer;
    private EditText syncCode;
    private EditText syncDevice;
    private Button saveSyncButton;
    private TextView syncTestResult;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        getWindow().setStatusBarColor(getColor(R.color.ink));
        getWindow().setNavigationBarColor(getColor(R.color.paper));

        smallCalHours = findViewById(R.id.smallCalHours);
        smallCalMinutes = findViewById(R.id.smallCalMinutes);
        bigCalHours = findViewById(R.id.bigCalHours);
        bigCalMinutes = findViewById(R.id.bigCalMinutes);
        sampleHours = findViewById(R.id.sampleHours);
        sampleMinutes = findViewById(R.id.sampleMinutes);
        notificationSwitch = findViewById(R.id.notificationSwitch);
        dayOffsetSwitch = findViewById(R.id.dayOffsetSwitch);

        findViewById(R.id.backButton).setOnClickListener(view -> finish());
        findViewById(R.id.saveSettingsButton).setOnClickListener(view -> saveSettings());
        findViewById(R.id.resetDefaultsButton).setOnClickListener(view -> resetDefaults());

        notificationSwitch.setChecked(NotificationSettings.isEnabled(this));
        notificationSwitch.setOnCheckedChangeListener((button, enabled) -> {
            NotificationSettings.setEnabled(this, enabled);
            if (enabled) {
                Toast.makeText(
                        this,
                        R.string.notifications_enabled,
                        Toast.LENGTH_SHORT
                ).show();
            } else {
                NotificationScheduler.cancelAll(this);
                Toast.makeText(
                        this,
                        R.string.notifications_disabled,
                        Toast.LENGTH_SHORT
                ).show();
            }
        });

        dayOffsetSwitch.setChecked(TimeDisplaySettings.useDayOffsets(this));
        dayOffsetSwitch.setOnCheckedChangeListener((button, enabled) ->
                TimeDisplaySettings.setUseDayOffsets(this, enabled));

        loadValues();
        configureSync();
    }

    private void configureSync() {
        syncServer = findViewById(R.id.syncServer);
        syncCode = findViewById(R.id.syncCode);
        syncDevice = findViewById(R.id.syncDevice);
        saveSyncButton = findViewById(R.id.saveSyncButton);
        syncTestResult = findViewById(R.id.syncTestResult);

        SyncSettings settings = SyncSettings.load(this);
        syncServer.setText(settings.server);
        syncCode.setText(settings.code);
        syncDevice.setText(settings.device);
        syncDevice.setHint(Build.MODEL);
        saveSyncButton.setOnClickListener(view -> saveAndTestSync());
    }

    private void saveAndTestSync() {
        String server = SyncSettings.normalizeServer(syncServer.getText().toString());
        String code = SyncSettings.normalizeCode(syncCode.getText().toString());
        if (server == null) {
            showSyncResult(R.string.sync_invalid_server);
            return;
        }
        if (code.isEmpty()) {
            code = SyncSettings.defaultCode(server);
        }
        if (code.isEmpty()) {
            showSyncResult(R.string.sync_missing_code);
            return;
        }
        SyncSettings.save(this, server, code, syncDevice.getText().toString());
        syncServer.setText(server);
        syncCode.setText(code);

        SyncSettings settings = SyncSettings.load(this);
        saveSyncButton.setEnabled(false);
        showSyncResult(R.string.sync_testing);
        new Thread(() -> {
            int result;
            try {
                result = new SyncClient(settings).download() == null
                        ? R.string.sync_connected_empty
                        : R.string.sync_connected;
            } catch (IOException exception) {
                result = SyncClient.errorMessage(exception);
            }
            int message = result;
            new Handler(Looper.getMainLooper()).post(() -> {
                saveSyncButton.setEnabled(true);
                showSyncResult(message);
            });
        }, "sync-test").start();
    }

    private void showSyncResult(int message) {
        syncTestResult.setText(message);
        syncTestResult.setVisibility(View.VISIBLE);
    }

    private void loadValues() {
        setDurationFields(
                MeasurementType.SMALL_CAL,
                smallCalHours,
                smallCalMinutes
        );
        setDurationFields(
                MeasurementType.BIG_CAL,
                bigCalHours,
                bigCalMinutes
        );
        setDurationFields(
                MeasurementType.SAMPLE,
                sampleHours,
                sampleMinutes
        );
    }

    private void setDurationFields(
            MeasurementType type,
            EditText hoursField,
            EditText minutesField
    ) {
        int totalMinutes = DurationSettings.getMinutes(this, type);
        hoursField.setText(String.valueOf(totalMinutes / 60));
        minutesField.setText(String.valueOf(totalMinutes % 60));
    }

    private void saveSettings() {
        Integer smallMinutes = readDuration(smallCalHours, smallCalMinutes);
        Integer bigMinutes = readDuration(bigCalHours, bigCalMinutes);
        Integer sampleTotalMinutes = readDuration(sampleHours, sampleMinutes);
        if (smallMinutes == null || bigMinutes == null || sampleTotalMinutes == null) {
            Toast.makeText(this, R.string.invalid_duration, Toast.LENGTH_LONG).show();
            return;
        }

        saveIfChanged(MeasurementType.SMALL_CAL, smallMinutes);
        saveIfChanged(MeasurementType.BIG_CAL, bigMinutes);
        saveIfChanged(MeasurementType.SAMPLE, sampleTotalMinutes);
        DurationSettings.apply(this);
        Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show();
        finish();
    }

    private void saveIfChanged(MeasurementType type, int minutes) {
        if (minutes != DurationSettings.getMinutes(this, type)) {
            DurationSettings.saveMinutes(this, type, minutes);
        }
    }

    private Integer readDuration(EditText hoursField, EditText minutesField) {
        try {
            int hours = Integer.parseInt(hoursField.getText().toString().trim());
            int minutes = Integer.parseInt(minutesField.getText().toString().trim());
            int totalMinutes = hours * 60 + minutes;
            if (hours < 0 || minutes < 0 || minutes > 59 || totalMinutes <= 0) {
                return null;
            }
            return totalMinutes;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private void resetDefaults() {
        DurationSettings.reset(this);
        loadValues();
        Toast.makeText(this, R.string.defaults_restored, Toast.LENGTH_SHORT).show();
    }
}
