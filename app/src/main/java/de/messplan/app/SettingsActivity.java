package de.messplan.app;

import android.app.Activity;
import android.os.Bundle;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.Toast;

public class SettingsActivity extends Activity {
    private EditText smallCalHours;
    private EditText smallCalMinutes;
    private EditText bigCalHours;
    private EditText bigCalMinutes;
    private EditText sampleHours;
    private EditText sampleMinutes;
    private Switch notificationSwitch;
    private Switch dayOffsetSwitch;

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
