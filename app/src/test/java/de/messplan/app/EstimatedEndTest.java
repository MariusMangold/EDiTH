package de.messplan.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import de.messplan.app.edithplus.EdithPlusActivity;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowToast;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/** "Set into EDiTH": an EDiTH+ estimate becomes the End time of a chosen queue entry. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class EstimatedEndTest {
    private static final long MINUTE = 60_000L;

    private ActivityController<MainActivity> controller;
    private Context context;

    @Before
    public void launch() {
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("measurement_schedule", Context.MODE_PRIVATE).edit()
                .putBoolean("notification_permission_asked", true)
                .putBoolean("exact_alarm_permission_asked", true).apply();
        controller = Robolectric.buildActivity(MainActivity.class).setup();
    }

    @After
    public void close() {
        controller.pause().stop().destroy();
    }

    @Test
    public void estimateSetsTheRunningEntrysEndAndShiftsTheRest() {
        click(R.id.addSmallButton);
        click(R.id.addMeasurementButton);
        long start = startEpoch();
        // EDiTH+ saw the Small cal an hour in and expects it to end 15 minutes after the plan.
        long estimatedEnd = start + (PlannerDurationDefaults.SMALL_CAL_MINUTES + 15) * MINUTE;
        returnEstimate(estimatedEnd, start + 60 * MINUTE);

        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("Set estimated end " + clock(estimatedEnd) + " for",
                shadowOf(dialog).getTitle().toString());
        ListView choices = dialog.getListView();
        assertEquals(2, choices.getCount());
        assertEquals("1 · Small cal · ends " + clock(start + PlannerDurationDefaults.SMALL_CAL_MINUTES * MINUTE),
                choices.getAdapter().getItem(0).toString());
        assertEquals("The running Small cal is suggested", 0, choices.getCheckedItemPosition());

        press(dialog, AlertDialog.BUTTON_POSITIVE);
        assertEquals("Estimated End time set", ShadowToast.getTextOfLatestToast());
        assertEquals(clock(estimatedEnd), endTime(0));
        long sampleEnd = estimatedEnd + PlannerDurationDefaults.SAMPLE_MINUTES * MINUTE;
        assertEquals("The Sample opens when the Small cal ends", clock(sampleEnd), endTime(1));
        assertTrue(context.getSharedPreferences("measurement_schedule", Context.MODE_PRIVATE)
                .getString("end_overrides", "").startsWith(estimatedEnd + ","));
    }

    @Test
    public void userCanChooseAnotherEntry() {
        click(R.id.addSmallButton);
        click(R.id.addMeasurementButton);
        long start = startEpoch();
        long sampleOpen = start + PlannerDurationDefaults.SMALL_CAL_MINUTES * MINUTE;
        long estimatedEnd = sampleOpen + 200 * MINUTE;
        // Observed during the Sample, so the Sample is suggested.
        returnEstimate(estimatedEnd, sampleOpen + 30 * MINUTE);

        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(1, dialog.getListView().getCheckedItemPosition());
        press(dialog, AlertDialog.BUTTON_POSITIVE);
        assertEquals(clock(sampleOpen), endTime(0));
        assertEquals(clock(estimatedEnd), endTime(1));
    }

    @Test
    public void emptyQueueAsksForAnEntryFirst() {
        returnEstimate(System.currentTimeMillis() + 60 * MINUTE, System.currentTimeMillis());
        assertEquals(context.getString(R.string.estimate_needs_queue), ShadowToast.getTextOfLatestToast());
        assertNull(ShadowAlertDialog.getLatestAlertDialog());
    }

    private void returnEstimate(long estimatedEnd, long observedAt) {
        click(R.id.edithPlusButton);
        ShadowActivity planner = shadowOf(controller.get());
        ShadowActivity.IntentForResult request = planner.getNextStartedActivityForResult();
        assertEquals(EdithPlusActivity.class.getName(), request.intent.getComponent().getClassName());
        planner.receiveResult(request.intent, Activity.RESULT_OK, new Intent()
                .putExtra(EdithPlusActivity.EXTRA_ESTIMATED_END, estimatedEnd)
                .putExtra(EdithPlusActivity.EXTRA_OBSERVED_AT, observedAt)
                .putExtra(EdithPlusActivity.EXTRA_SCRIPT, "cal5small.s54"));
        shadowOf(Looper.getMainLooper()).idle();
    }

    private long startEpoch() {
        return context.getSharedPreferences("measurement_schedule", Context.MODE_PRIVATE)
                .getLong("start_epoch", 0L);
    }

    private String clock(long epochMillis) {
        ZonedDateTime start = Instant.ofEpochMilli(startEpoch()).atZone(ZoneId.systemDefault());
        ZonedDateTime moment = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault());
        return ScheduleTimeFormatter.format(start, moment, TimeDisplaySettings.useDayOffsets(context))
                .replace('\n', ' ');
    }

    private String endTime(int entry) {
        LinearLayout rows = controller.get().findViewById(R.id.queueRows);
        LinearLayout row = (LinearLayout) rows.getChildAt(entry * 2); // Entries alternate with dividers.
        return ((TextView) row.getChildAt(3)).getText().toString().replace('\n', ' ');
    }

    private void click(int viewId) {
        assertTrue(controller.get().findViewById(viewId).performClick());
    }

    private void press(AlertDialog dialog, int button) {
        dialog.getButton(button).performClick();
        shadowOf(Looper.getMainLooper()).idle();
    }
}
