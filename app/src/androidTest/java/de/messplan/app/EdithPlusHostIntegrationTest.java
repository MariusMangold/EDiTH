package de.messplan.app;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.core.content.FileProvider;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

import de.messplan.app.edithplus.EdithPlusActivity;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class EdithPlusHostIntegrationTest {
    private static final String SCHEDULE_PREFS = "measurement_schedule";
    private static final String QUEUE = "queue";
    private static final String[] PROMPT_KEYS = {
            "notification_permission_asked", "exact_alarm_permission_asked"
    };

    @Test
    public void opensFromPlannerAndReturnsToTheSameQueue() {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        SharedPreferences preferences = instrumentation.getTargetContext()
                .getSharedPreferences(SCHEDULE_PREFS, Context.MODE_PRIVATE);
        Map<String, ?> before = preferences.getAll();
        String oldQueue = preferences.getString(QUEUE, "");
        boolean seedQueue = oldQueue == null || oldQueue.trim().isEmpty();
        SharedPreferences.Editor setup = preferences.edit();
        if (seedQueue) {
            // A calibration exercises the queue without generating a sample reminder.
            setup.putString(QUEUE, MeasurementType.SMALL_CAL.name());
        }
        for (String key : PROMPT_KEYS) {
            setup.putBoolean(key, true);
        }

        Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(
                EdithPlusActivity.class.getName(), null, false);
        try {
            assertTrue("Could not prepare the planner fixture", setup.commit());
            try (ActivityScenario<MainActivity> planner = ActivityScenario.launch(MainActivity.class)) {
                AtomicReference<List<String>> expectedRows = new AtomicReference<>();
                String expectedQueue = preferences.getString(QUEUE, "");
                planner.onActivity(activity -> {
                    List<String> rows = labelsOf(activity.findViewById(R.id.queueRows));
                    assertFalse("Expected a visible queued entry in the planner", rows.isEmpty());
                    if (seedQueue) {
                        assertTrue(rows.contains(MeasurementType.SMALL_CAL.getDisplayName()));
                    }
                    expectedRows.set(rows);
                    assertTrue(activity.findViewById(R.id.edithPlusButton).performClick());
                });

                Activity feature = instrumentation.waitForMonitorWithTimeout(monitor, 30_000);
                assertNotNull("The planner button should launch EdithPlusActivity", feature);
                try {
                    instrumentation.waitForIdleSync();
                    instrumentation.runOnMainSync(() -> {
                        View content = feature.findViewById(android.R.id.content);
                        assertNotNull("EDiTH+ toolbar is visible", findShownLabel(content, "EDiTH+"));
                        TextView back = findShownLabel(content, "Back to planner");
                        assertNotNull("The feature home has a return action", back);
                        assertTrue(Objects.requireNonNull(back).performClick());
                    });
                    waitForPlannerResume(planner);
                    planner.onActivity(activity -> assertEquals(
                            expectedRows.get(), labelsOf(activity.findViewById(R.id.queueRows))));
                    assertEquals(expectedQueue, preferences.getString(QUEUE, ""));
                } finally {
                    instrumentation.runOnMainSync(() -> {
                        if (!feature.isFinishing()) {
                            feature.finish();
                        }
                    });
                }
            }
        } finally {
            instrumentation.removeMonitor(monitor);
            SharedPreferences.Editor restore = preferences.edit();
            if (seedQueue) {
                if (before.containsKey(QUEUE)) {
                    restore.putString(QUEUE, oldQueue);
                } else {
                    restore.remove(QUEUE);
                }
            }
            for (String key : PROMPT_KEYS) {
                if (before.containsKey(key)) {
                    restore.putBoolean(key, Boolean.TRUE.equals(before.get(key)));
                } else {
                    restore.remove(key);
                }
            }
            assertTrue("Could not restore the planner fixture", restore.commit());
        }
    }

    @Test
    public void cameraCacheUriResolvesSeparatelyFromPlannerSharing() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String cameraAuthority = context.getPackageName() + ".edithplus.photos";
        String plannerAuthority = context.getPackageName() + ".planfiles";
        PackageManager manager = context.getPackageManager();

        ProviderInfo camera = manager.resolveContentProvider(cameraAuthority, PackageManager.GET_META_DATA);
        ProviderInfo planner = manager.resolveContentProvider(plannerAuthority, 0);
        assertNotNull("The embedded camera provider must resolve", camera);
        assertNotNull("The planner share provider must still resolve", planner);
        assertEquals(FileProvider.class.getName(), camera.name);
        assertEquals(PlanFileProvider.class.getName(), planner.name);
        assertNotEquals(camera.authority, planner.authority);
        assertFalse(camera.exported);
        assertTrue(camera.grantUriPermissions);

        File directory = new File(context.getCacheDir(), "photos");
        directory.mkdirs();
        assertTrue(directory.isDirectory());
        File photo = File.createTempFile("edithplus-integration-", ".jpg", directory);
        try {
            try (FileOutputStream output = new FileOutputStream(photo)) {
                output.write(0x5e);
            }
            Uri uri = FileProvider.getUriForFile(context, cameraAuthority, photo);
            assertEquals(cameraAuthority, uri.getAuthority());
            try (InputStream input = context.getContentResolver().openInputStream(uri)) {
                assertNotNull("The generated camera URI must open", input);
                assertEquals(0x5e, input.read());
                assertEquals(-1, input.read());
            }
        } finally {
            assertTrue("Could not remove the camera fixture", photo.delete());
        }
    }

    private static void waitForPlannerResume(ActivityScenario<MainActivity> planner) {
        long deadline = SystemClock.elapsedRealtime() + 10_000;
        Lifecycle.State state;
        do {
            state = planner.getState();
            if (state == Lifecycle.State.RESUMED) {
                return;
            }
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        assertEquals("Back to planner should resume the original activity", Lifecycle.State.RESUMED, state);
    }

    private static List<String> labelsOf(View view) {
        List<String> labels = new ArrayList<>();
        collectLabels(view, labels);
        return labels;
    }

    private static void collectLabels(View view, List<String> labels) {
        if (view instanceof TextView) {
            labels.add(((TextView) view).getText().toString());
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                collectLabels(group.getChildAt(index), labels);
            }
        }
    }

    private static TextView findShownLabel(View view, String label) {
        if (view instanceof TextView && view.isShown() && label.contentEquals(((TextView) view).getText())) {
            return (TextView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                TextView match = findShownLabel(group.getChildAt(index), label);
                if (match != null) {
                    return match;
                }
            }
        }
        return null;
    }
}
