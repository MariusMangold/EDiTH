package de.messplan.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import android.content.Context;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class PlannerDurationTest {
    @Test
    public void defaultsReachTheQueueAndSettingsAndExistingOverridesCanBeReset() {
        try (ActivityController<MainActivity> app = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity planner = app.get();
            for (MeasurementType type : MeasurementType.values()) {
                assertEquals(type.getDefaultMinutes(), type.getDuration().toMinutes());
            }
            assertButton(planner, R.id.addBigButton, MeasurementType.BIG_CAL);
            assertButton(planner, R.id.addSmallButton, MeasurementType.SMALL_CAL);
            assertButton(planner, R.id.addMeasurementButton, MeasurementType.SAMPLE);
            planner.findViewById(R.id.addMeasurementButton).performClick();
            LinearLayout rows = planner.findViewById(R.id.queueRows);
            ViewGroup first = (ViewGroup) rows.getChildAt(0);
            LocalTime start = LocalTime.parse(((TextView) planner.findViewById(R.id.startTimeText)).getText());
            String expected = start.plusMinutes(PlannerDurationDefaults.SAMPLE_MINUTES)
                    .format(DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT));
            assertEquals(expected, ((TextView) first.getChildAt(3)).getText().toString().substring(0, 5));

            DurationSettings.saveMinutes(planner, MeasurementType.SAMPLE, 245);
            try (ActivityController<SettingsActivity> screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
                SettingsActivity settings = screen.get();
                assertFields(settings, R.id.smallCalHours, R.id.smallCalMinutes, PlannerDurationDefaults.SMALL_CAL_MINUTES);
                assertFields(settings, R.id.bigCalHours, R.id.bigCalMinutes, PlannerDurationDefaults.BIG_CAL_MINUTES);
                assertFields(settings, R.id.sampleHours, R.id.sampleMinutes, 245);
                ((EditText) settings.findViewById(R.id.bigCalHours)).setText("6");
                settings.findViewById(R.id.saveSettingsButton).performClick();
            }
            assertFalse(planner.getSharedPreferences("duration_settings", Context.MODE_PRIVATE)
                    .contains("duration_small_cal"));
            assertEquals(245, DurationSettings.getMinutes(planner, MeasurementType.SAMPLE));
            try (ActivityController<SettingsActivity> screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
                screen.get().findViewById(R.id.resetDefaultsButton).performClick();
                assertFields(screen.get(), R.id.sampleHours, R.id.sampleMinutes, PlannerDurationDefaults.SAMPLE_MINUTES);
                assertFields(screen.get(), R.id.bigCalHours, R.id.bigCalMinutes, PlannerDurationDefaults.BIG_CAL_MINUTES);
            }
        }
    }

    private static void assertButton(MainActivity planner, int id, MeasurementType type) {
        assertEquals(planner.getString(R.string.add_button_format, type.getDisplayName(), type.getDurationLabel()),
                ((TextView) planner.findViewById(id)).getText().toString());
    }

    private static void assertFields(SettingsActivity settings, int hours, int minutes, int expected) {
        assertEquals(String.valueOf(expected / 60), ((EditText) settings.findViewById(hours)).getText().toString());
        assertEquals(String.valueOf(expected % 60), ((EditText) settings.findViewById(minutes)).getText().toString());
    }
}
