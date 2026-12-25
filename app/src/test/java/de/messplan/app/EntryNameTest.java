package de.messplan.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Looper;
import android.view.MenuItem;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowPopupMenu;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class EntryNameTest {
    private ActivityController<MainActivity> controller;

    @Before
    public void launch() {
        Context context = RuntimeEnvironment.getApplication();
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
    public void renameAnyTypeAndRestoreDefaultWithoutChangingOtherEntriesOrTimes() {
        click(R.id.addSmallButton);
        click(R.id.addSmallButton);
        click(R.id.addBigButton);
        click(R.id.addMeasurementButton);
        String originalEnd = endTime(0);
        String finalEnd = endTime(3);

        edit(0).setText("  Helium A  ");
        press(AlertDialog.BUTTON_POSITIVE);
        edit(2).setText("Neon B");
        controller.recreate();
        assertEquals("Neon B", input().getText().toString());
        press(AlertDialog.BUTTON_POSITIVE);
        edit(3).setText("Probe Kühlwasser 7");
        press(AlertDialog.BUTTON_POSITIVE);
        controller.recreate();

        assertEquals("Helium A", name(0));
        assertEquals("Small cal", name(1));
        assertEquals("Neon B", name(2));
        assertTrue(detail(0).startsWith("Small cal · "));
        assertTrue(detail(2).startsWith("Big cal · "));
        assertEquals("Probe Kühlwasser 7", name(3));
        assertTrue(detail(3).startsWith("Sample · "));
        assertEquals(originalEnd, endTime(0));
        assertEquals(finalEnd, endTime(3));

        assertEquals("Helium A", edit(0).getText().toString());
        input().setText("Discard");
        press(AlertDialog.BUTTON_NEGATIVE);
        assertEquals("Helium A", name(0));
        edit(0).setText(" ");
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals("Small cal", name(0));
        assertEquals("Neon B", name(2));
        edit(3).setText("");
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals("Sample", name(3));
    }

    @Test
    public void namedEntryMovesWithItsRowAndSurvivesSharingClearingAndLoading() {
        click(R.id.addBigButton);
        click(R.id.addSmallButton);
        click(R.id.addBigButton);
        click(R.id.addMeasurementButton);
        rowAction(3, R.string.rename_entry);
        shadowOf(Looper.getMainLooper()).idle();
        input().setText("Quelle | Süd");
        press(AlertDialog.BUTTON_POSITIVE);
        String custom = "Δ 7, Kühler | 2";
        edit(0).setText(custom);
        press(AlertDialog.BUTTON_POSITIVE);
        rowAction(0, R.string.move_down);
        assertEquals("Small cal", name(0));
        assertEquals(custom, name(1));
        rowAction(0, R.string.remove);
        assertEquals(custom, name(0));
        assertEquals("Big cal", name(1));

        click(R.id.sharePlanButton);
        Intent chooser = shadowOf(controller.get()).getNextStartedActivity();
        Intent share = chooser.getParcelableExtra(Intent.EXTRA_INTENT);
        Uri exported = share.getParcelableExtra(Intent.EXTRA_STREAM);
        click(R.id.clearButton);
        press(AlertDialog.BUTTON_POSITIVE);
        controller.newIntent(new Intent(Intent.ACTION_VIEW, exported));
        assertEquals(custom, name(0));
        assertEquals("Big cal", name(1));
        assertEquals("Quelle | Süd", name(2));
        controller.recreate();
        assertEquals(custom, name(0));
        assertEquals("Quelle | Süd", name(2));
    }

    @Test
    public void unnamedLastEntryKeepsItsDefaultNameAfterARestart() {
        click(R.id.addBigButton);
        click(R.id.addMeasurementButton);
        edit(0).setText("Neon B");
        press(AlertDialog.BUTTON_POSITIVE);
        controller.pause().stop().destroy();
        // What Android reads back from its preferences file for "Neon B\n".
        RuntimeEnvironment.getApplication().getSharedPreferences("measurement_schedule", Context.MODE_PRIVATE)
                .edit().putString("calibration_names", "Neon B\n    ").commit();
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        assertEquals("Neon B", name(0));
        assertEquals("Sample", name(1));
    }

    private void click(int viewId) {
        assertTrue(controller.get().findViewById(viewId).performClick());
    }

    private LinearLayout row(int entry) {
        LinearLayout rows = controller.get().findViewById(R.id.queueRows);
        return (LinearLayout) rows.getChildAt(entry * 2); // Entries alternate with dividers.
    }

    private String name(int entry) {
        LinearLayout cell = (LinearLayout) row(entry).getChildAt(0);
        return ((TextView) cell.getChildAt(0)).getText().toString();
    }

    private String detail(int entry) {
        LinearLayout cell = (LinearLayout) row(entry).getChildAt(0);
        return ((TextView) cell.getChildAt(1)).getText().toString();
    }

    private String endTime(int entry) {
        return ((TextView) row(entry).getChildAt(3)).getText().toString();
    }

    private EditText edit(int entry) {
        assertTrue(row(entry).getChildAt(0).performClick());
        shadowOf(Looper.getMainLooper()).idle();
        return input();
    }

    private EditText input() {
        return ShadowAlertDialog.getLatestAlertDialog().findViewById(R.id.entryName);
    }

    private void press(int button) {
        ShadowAlertDialog.getLatestAlertDialog().getButton(button).performClick();
        shadowOf(Looper.getMainLooper()).idle();
    }

    private void rowAction(int entry, int actionLabel) {
        LinearLayout row = row(entry);
        View actions = row.getChildAt(row.getChildCount() - 1);
        assertTrue(actions.performClick());
        PopupMenu popup = ShadowPopupMenu.getLatestPopupMenu();
        for (int i = 0; i < popup.getMenu().size(); i++) {
            MenuItem item = popup.getMenu().getItem(i);
            if (controller.get().getString(actionLabel).contentEquals(item.getTitle())) {
                assertTrue(popup.getMenu().performIdentifierAction(item.getItemId(), 0));
                return;
            }
        }
        throw new AssertionError("Missing row action " + actionLabel);
    }
}
