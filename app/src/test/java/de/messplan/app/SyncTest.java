package de.messplan.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

import org.json.JSONObject;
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
import org.robolectric.shadows.ShadowToast;

import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Uploading and downloading plans, against a server that answers like server/edith_sync.py. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SyncTest {
    private static final long UPLOADED_AT = 1_800_000_000_000L;
    private static final String PLAN = "EDITH_PLAN_V3\nstart_epoch=1799990000000\nmanual_start=true\n"
            + "small_cal_minutes=61\nbig_cal_minutes=62\nsample_minutes=63\n"
            + "entry=BIG_CAL||||Prüfgas | 5\nentry=SAMPLE||||Quelle Süd\n";

    private final MockWebServer server = new MockWebServer();
    private ActivityController<MainActivity> controller;
    private Context context;

    @Before
    public void launch() throws Exception {
        server.start();
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("measurement_schedule", Context.MODE_PRIVATE).edit()
                .putBoolean("notification_permission_asked", true)
                .putBoolean("exact_alarm_permission_asked", true).apply();
        SyncSettings.save(context, serverAddress(), "abcd2345", "Anna");
        controller = Robolectric.buildActivity(MainActivity.class).setup();
    }

    @After
    public void close() throws Exception {
        controller.pause().stop().destroy();
        server.shutdown();
    }

    @Test
    public void uploadSendsThePlanAndRemembersItsVersion() throws Exception {
        assertFalse("An empty queue has nothing to upload", view(R.id.uploadPlanButton).isEnabled());
        click(R.id.addBigButton);
        answer(200, new JSONObject().put("version", 7));
        click(R.id.uploadPlanButton);
        awaitSync();

        RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
        assertEquals("PUT /v1/plan HTTP/1.1", request.getRequestLine());
        assertEquals("abcd2345", request.getHeader("X-EDiTH-Code"));
        JSONObject body = new JSONObject(request.getBody().readUtf8());
        assertEquals("Anna", body.getString("device"));
        assertEquals(0, body.getInt("base_version"));
        assertEquals(MeasurementType.BIG_CAL,
                ScheduleFileCodec.decode(body.getString("plan")).getEntries().get(0).getType());
        assertEquals("Plan uploaded", ShadowToast.getTextOfLatestToast());
        assertEquals(7, SyncSettings.load(context).version);
        assertTrue(text(R.id.syncStatusText).startsWith("Last synced: plan uploaded "));

        answer(200, new JSONObject().put("version", 8));
        click(R.id.uploadPlanButton);
        awaitSync();
        assertEquals(7, uploadedBaseVersion());
    }

    @Test
    public void somebodyElsesPlanIsOnlyOverwrittenOnConfirmation() throws Exception {
        click(R.id.addMeasurementButton);
        answer(409, new JSONObject().put("error", "conflict").put("version", 5).put("device", "Ben"));
        click(R.id.uploadPlanButton);
        awaitSync();
        assertEquals(0, uploadedBaseVersion());

        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("Overwrite newer plan?", shadowOf(dialog).getTitle().toString());
        assertTrue(shadowOf(dialog).getMessage().toString().startsWith("Ben uploaded a plan on "));
        assertEquals("Nothing is stored before the user decides", 0, SyncSettings.load(context).version);

        answer(200, new JSONObject().put("version", 6));
        press(dialog, AlertDialog.BUTTON_POSITIVE);
        awaitSync();
        assertEquals(5, uploadedBaseVersion());
        assertEquals(6, SyncSettings.load(context).version);
    }

    @Test
    public void downloadReplacesThePlanAfterConfirmation() throws Exception {
        click(R.id.addSmallButton);
        answer(200, new JSONObject().put("version", 3).put("device", "Ben").put("plan", PLAN));
        click(R.id.downloadPlanButton);
        awaitSync();

        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("Load plan from Ben?", shadowOf(dialog).getTitle().toString());
        assertTrue(shadowOf(dialog).getMessage().toString().contains("2 entries"));
        assertEquals("The old plan stays until the user agrees", 1, entryCount());
        assertEquals(0, SyncSettings.load(context).version);

        press(dialog, AlertDialog.BUTTON_POSITIVE);
        assertEquals(2, entryCount());
        assertEquals("Prüfgas | 5\nQuelle Süd", context.getSharedPreferences("measurement_schedule", Context.MODE_PRIVATE)
                .getString("calibration_names", "").trim());
        assertEquals(62, DurationSettings.getMinutes(context, MeasurementType.BIG_CAL));

        server.takeRequest(5, TimeUnit.SECONDS); // The download.
        answer(200, new JSONObject().put("version", 4));
        click(R.id.uploadPlanButton);
        awaitSync();
        String uploaded = new JSONObject(server.takeRequest(5, TimeUnit.SECONDS).getBody().readUtf8()).getString("plan");
        assertTrue("Uploads keep the names", uploaded.endsWith(
                "entry=BIG_CAL||||Prüfgas | 5\nentry=SAMPLE||||Quelle Süd\n"));
        assertEquals(4, SyncSettings.load(context).version);
    }

    @Test
    public void cancelledDownloadKeepsThePlan() throws Exception {
        click(R.id.addSmallButton);
        answer(200, new JSONObject().put("version", 3).put("device", "Ben").put("plan", PLAN));
        click(R.id.downloadPlanButton);
        awaitSync();
        press(ShadowAlertDialog.getLatestAlertDialog(), AlertDialog.BUTTON_NEGATIVE);
        assertEquals(1, entryCount());
        assertEquals("The next upload must still warn about Ben's plan", 0, SyncSettings.load(context).version);
    }

    @Test
    public void failuresAreExplainedAndChangeNothing() throws Exception {
        click(R.id.addSmallButton);
        assertDownloadFails(R.string.sync_no_plan, 404, "{\"error\":\"no_plan\"}");
        assertDownloadFails(R.string.sync_unknown_code, 401, "{\"error\":\"unknown_code\"}");
        assertDownloadFails(R.string.sync_unexpected_answer, 404, "<html>Coming soon</html>");
        assertDownloadFails(R.string.sync_unexpected_answer, 200, "<html>Hello</html>");
        assertDownloadFails(R.string.sync_unexpected_answer, 302, "");
        assertDownloadFails(R.string.sync_invalid_plan, 200, new JSONObject().put("version", 1)
                .put("uploaded_at", UPLOADED_AT).put("device", "Ben")
                .put("plan", "EDITH_PLAN_V9\n").toString());
        server.shutdown();
        click(R.id.downloadPlanButton);
        awaitSync();
        assertEquals(context.getString(R.string.sync_unreachable), ShadowToast.getTextOfLatestToast());
        assertNull(ShadowAlertDialog.getLatestAlertDialog());
        assertEquals(1, entryCount());
    }

    @Test
    public void withoutACodeSyncOpensTheSettings() {
        SyncSettings.save(context, serverAddress(), "", "");
        click(R.id.downloadPlanButton);
        assertEquals(SettingsActivity.class.getName(),
                shadowOf(controller.get()).getNextStartedActivity().getComponent().getClassName());
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void anotherPlanStartsWithoutAKnownVersion() throws Exception {
        SyncSettings before = SyncSettings.load(context);
        SyncClient.RemotePlan synced = remoteVersion(4);
        before.saveVersion(context, synced);
        SyncSettings.save(context, before.server, before.code, "New name");
        assertEquals(4, SyncSettings.load(context).version);
        SyncSettings.save(context, before.server, "other", "New name");
        assertEquals(0, SyncSettings.load(context).version);
        before.saveVersion(context, synced); // A late answer for the old code.
        assertEquals(0, SyncSettings.load(context).version);
    }

    @Test
    public void serverAddressesAndCodesAreNormalized() {
        assertEquals("https://me.pythonanywhere.com", SyncSettings.normalizeServer(" me.pythonanywhere.com/ "));
        assertEquals("https://example.org/edith", SyncSettings.normalizeServer("https://example.org/edith/"));
        for (String invalid : new String[] {"https://", "two words", "ftp://example.org",
                "https://user@example.org", "https://example.org/?a=b"}) {
            assertNull(invalid, SyncSettings.normalizeServer(invalid));
        }
        assertEquals("abcd2345", SyncSettings.normalizeCode(" ABCD-2345 "));
    }

    @Test
    public void theDefaultServerCanBeReplacedAndRestored() {
        context.getSharedPreferences("sync_settings", Context.MODE_PRIVATE).edit().clear().commit();
        assertEquals("https://edithserver.pythonanywhere.com", SyncSettings.load(context).server);
        assertEquals(SyncSettings.DEFAULT_CODE, SyncSettings.load(context).code);
        assertTrue("Sync works without any settings", SyncSettings.load(context).isConfigured());
        assertEquals("The default is usable as it is", SyncSettings.DEFAULT_SERVER,
                SyncSettings.normalizeServer(SyncSettings.DEFAULT_SERVER));
        try (ActivityController<SettingsActivity> settings =
                     Robolectric.buildActivity(SettingsActivity.class).setup()) {
            assertEquals(SyncSettings.DEFAULT_SERVER,
                    ((EditText) settings.get().findViewById(R.id.syncServer)).getText().toString());
            assertEquals(SyncSettings.DEFAULT_CODE,
                    ((EditText) settings.get().findViewById(R.id.syncCode)).getText().toString());
        }

        SyncSettings.save(context, "https://example.org/edith", "", "Anna");
        assertEquals("The default code is only for the default server", "", SyncSettings.load(context).code);
        assertFalse(SyncSettings.load(context).isConfigured());

        SyncSettings.save(context, "https://example.org/edith", "abcd2345", "Anna");
        assertEquals("https://example.org/edith", SyncSettings.load(context).server);
        assertTrue(SyncSettings.load(context).isConfigured());

        SyncSettings.save(context, SyncSettings.normalizeServer(" "), "abcd2345", "Anna");
        assertEquals(SyncSettings.DEFAULT_SERVER, SyncSettings.load(context).server);
        assertEquals("Another code still works on the default server", "abcd2345", SyncSettings.load(context).code);

        SyncSettings.save(context, SyncSettings.DEFAULT_SERVER, SyncSettings.DEFAULT_CODE, "Anna");
        assertEquals(SyncSettings.DEFAULT_CODE, SyncSettings.load(context).code);
        assertFalse("A later version can change the default code",
                context.getSharedPreferences("sync_settings", Context.MODE_PRIVATE).contains("code"));
    }

    @Test
    public void settingsSaveAndTestTheConnection() throws Exception {
        try (ActivityController<SettingsActivity> settings =
                     Robolectric.buildActivity(SettingsActivity.class).setup()) {
            SettingsActivity activity = settings.get();
            TextView result = activity.findViewById(R.id.syncTestResult);
            ((EditText) activity.findViewById(R.id.syncServer)).setText("not a server");
            activity.findViewById(R.id.saveSyncButton).performClick();
            assertEquals(context.getString(R.string.sync_invalid_server), result.getText().toString());
            assertEquals("Invalid input is not saved", serverAddress(), SyncSettings.load(context).server);

            ((EditText) activity.findViewById(R.id.syncServer)).setText(serverAddress() + "/");
            ((EditText) activity.findViewById(R.id.syncCode)).setText("WXYZ-6789");
            server.enqueue(new MockResponse().setResponseCode(404).setBody("{\"error\":\"no_plan\"}"));
            activity.findViewById(R.id.saveSyncButton).performClick();
            await(() -> activity.findViewById(R.id.saveSyncButton).isEnabled());
            assertEquals(context.getString(R.string.sync_connected_empty), result.getText().toString());
            assertEquals("wxyz6789", server.takeRequest(5, TimeUnit.SECONDS).getHeader("X-EDiTH-Code"));
            assertEquals(serverAddress(), SyncSettings.load(context).server);
        }
    }

    private SyncClient.RemotePlan remoteVersion(int version) throws Exception {
        answer(200, new JSONObject().put("version", version).put("plan", PLAN));
        SyncClient.RemotePlan[] result = new SyncClient.RemotePlan[1];
        Thread download = new Thread(() -> {
            try {
                result[0] = new SyncClient(SyncSettings.load(context)).download();
            } catch (java.io.IOException exception) {
                throw new AssertionError(exception);
            }
        });
        download.start();
        download.join();
        assertNotNull(result[0]);
        return result[0];
    }

    private void assertDownloadFails(int message, int status, String body) {
        ShadowToast.reset();
        server.enqueue(new MockResponse().setResponseCode(status).setBody(body));
        click(R.id.downloadPlanButton);
        awaitSync();
        assertEquals(context.getString(message), ShadowToast.getTextOfLatestToast());
    }

    private void answer(int status, JSONObject body) throws Exception {
        body.put("uploaded_at", UPLOADED_AT);
        if (!body.has("device")) {
            body.put("device", "Anna");
        }
        server.enqueue(new MockResponse().setResponseCode(status).setBody(body.toString()));
    }

    private int uploadedBaseVersion() throws Exception {
        RecordedRequest latest = null;
        RecordedRequest request;
        while ((request = server.takeRequest(100, TimeUnit.MILLISECONDS)) != null) {
            latest = request;
        }
        return new JSONObject(latest.getBody().readUtf8()).getInt("base_version");
    }

    private String serverAddress() {
        return "http://" + server.getHostName() + ":" + server.getPort();
    }

    private int entryCount() {
        LinearLayout rows = controller.get().findViewById(R.id.queueRows);
        return (rows.getChildCount() + 1) / 2; // Entries alternate with dividers.
    }

    private void awaitSync() {
        await(() -> view(R.id.downloadPlanButton).isEnabled());
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            assertTrue("Timed out", System.nanoTime() < deadline);
            try {
                Thread.sleep(5);
            } catch (InterruptedException exception) {
                throw new AssertionError(exception);
            }
            shadowOf(Looper.getMainLooper()).idle();
        }
    }

    private View view(int id) {
        return controller.get().findViewById(id);
    }

    private String text(int id) {
        return ((TextView) view(id)).getText().toString();
    }

    private void click(int id) {
        assertTrue(view(id).performClick());
    }

    private void press(AlertDialog dialog, int button) {
        dialog.getButton(button).performClick();
        shadowOf(Looper.getMainLooper()).idle();
    }
}
